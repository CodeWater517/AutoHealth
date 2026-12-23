from collections import defaultdict
from datetime import date, timedelta
from math import fsum
from statistics import fmean

from sqlalchemy import select

from .models import Record

NUTRIENTS = {
    "kcal": "amount",
    "protein_g": "protein",
    "carbs_g": "carbs",
    "fat_g": "fat",
}


def total(values):
    known = [x for x in values if x is not None]
    return fsum(known) if known else None


def volume(data):
    if data.get("setDetails"):
        return fsum(s["weight"] * s["reps"] for s in data["setDetails"])
    if data.get("sets") and data.get("amount") is not None:
        return data["sets"] * data["reps"] * data["amount"]


def training_stats(workouts):
    groups = defaultdict(list)
    for _, w in workouts:
        groups[w["name"]].append(w)
    return {
        "training_days": len({w["date"] for _, w in workouts}),
        "sessions": len({w.get("sessionId") or row_id for row_id, w in workouts}),
        "volume_kg": total(volume(w) for _, w in workouts),
        "by_exercise": {
            name: {
                "volume_kg": total(volume(w) for w in group),
                "sets": total(
                    len(w.get("setDetails", [])) or w.get("sets") for w in group
                ),
            }
            for name, group in groups.items()
        },
        "duration_seconds": total(
            w["duration"] * 60 for _, w in workouts if w.get("duration") is not None
        ),
        "distance_m": total(
            w["distance"] * 1000 for _, w in workouts if w.get("distance") is not None
        ),
        "burn_kcal": total(w.get("burn") for _, w in workouts),
    }


def nutrition_stats(foods):
    sums, means = {}, {}
    for unit, key in NUTRIENTS.items():
        known = [f for f in foods if f.get(key) is not None]
        sums[unit] = total(f[key] for f in known)
        means[unit] = sums[unit] / len({f["date"] for f in known}) if known else None
    return {"nutrition": sums, "nutrition_daily_mean": means}


def add_reading(readings, row):
    """Keep one reading per metric and local day, just like the mobile log."""
    data = row.data
    day = readings.setdefault(row.local_date, {})
    key = data["measure"]
    reading = (data.get("measuredTime") or "", row.id, data["amount"])
    if key not in day or reading > day[key]:
        day[key] = reading


def weekly_comparison(readings, measure, end):
    current, previous = [], []
    for day, values in readings.items():
        age = (end - day).days
        if measure in values and 0 <= age < 14:
            (current if age < 7 else previous).append(values[measure][2])
    now = fmean(current) if current else None
    baseline = fmean(previous) if previous else None
    return {
        "mean_7d": now,
        "previous_mean_7d": baseline,
        "days": len(current),
        "previous_days": len(previous),
        "delta": now - baseline if current and previous else None,
    }


def summarize(db, user, end: date, days: int):
    start = end - timedelta(days=days - 1)
    # Weekly reference periods are fixed, independently of the selected chart range.
    earliest = min(start, end - timedelta(days=13))
    rows = db.scalars(
        select(Record).where(
            Record.user_id == user.id,
            Record.deleted.is_(False),
            Record.local_date.between(earliest, end),
        )
    )
    workouts, foods, readings = [], [], {}
    for row in rows:
        data = row.data
        if row.kind == "health":
            add_reading(readings, row)
        elif row.local_date >= start:
            if row.kind == "workout":
                workouts.append((row.id, data))
            elif row.kind == "nutrition":
                foods.append(data)
    weight = weekly_comparison(readings, "体重", end)
    return {
        "start": start,
        "end": end,
        "days": days,
        **training_stats(workouts),
        **nutrition_stats(foods),
        "weight_mean_7d_kg": weight["mean_7d"],
        "weight_change_percent": weight["delta"] / weight["previous_mean_7d"] * 100
        if weight["delta"] is not None and weight["previous_mean_7d"]
        else None,
        "recovery": {
            measure: weekly_comparison(readings, measure, end)
            for measure in ("静息心率", "心率变异性", "睡眠时长")
        },
        "daily_health": {
            d.isoformat(): {k: item[2] for k, item in day.items()}
            for d, day in sorted(readings.items())
            if d >= start
        },
    }
