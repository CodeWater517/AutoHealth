"""Read-only, deterministic coach tools. No database, LLM or network access."""

from collections import defaultdict
from datetime import date, timedelta
from math import fsum
from statistics import fmean

from ..analytics import NUTRIENTS, nutrition_stats, total, training_stats
from .coaching import goal_review, lifting, plan_review
from .evidence import METHODS, PAPERS
from .metrics import (
    BASELINE,
    MEASURED,
    measured_series,
    personal_baseline,
    resting_energy,
    running_pace,
    set_effort,
    sleep_dispersion,
    waist_ratios,
)
from .observations import Finding, Snapshot, display_label, fmt, ratio
from .skills import Window

RECOVERY = {"睡眠时长": "小时", "静息心率": "次/分", "心率变异性": "ms"}
FOOD = {
    "kcal": ("热量", "千卡"),
    "protein_g": ("蛋白质", "克"),
    "carbs_g": ("碳水", "克"),
    "fat_g": ("脂肪", "克"),
}


def body_mass_index(data):
    weights = data.series("体重")
    day = max(weights, default=None)
    metres = (data.height_cm or 0) / 100
    bmi = ratio(weights[day], metres**2) if day else None
    metrics = {"bmi": bmi, "date": day.isoformat() if day else None}
    if bmi is None:
        return Finding(
            metrics,
            "计算 BMI 需要档案里的身高（厘米）和本期体重（千克），请检查这两项。",
        )
    return Finding(
        metrics,
        f"按 {day} 的体重和档案身高计算，BMI 为 {fmt(bmi)} kg/m²。",
        ("bmi",),
        ("BMI 无法区分脂肪和肌肉，不能单独反映健康状况。",),
    )


def body_fat_log(data):
    values = data.series("体脂率")
    metrics = {
        "days": len(values),
        "mean_percent": fmean(values.values()) if values else None,
    }
    if not values:
        return Finding(metrics, "本期没有体脂率记录。")
    day = max(values)
    return Finding(
        metrics,
        f"最近体脂率读数为 {fmt(values[day])}%（{day}），"
        f"{len(values)} 天记录均值为 {fmt(metrics['mean_percent'])}%。",
        ("impedance",),
        ("若使用生物电阻抗秤，体内水分会影响估算，建议固定设备和测量条件。",),
    )


def daily_steps(data):
    values = data.series("步数")
    metrics = {
        "days": len(values),
        "total": total(values.values()),
        "mean": fmean(values.values()) if values else None,
    }
    if not values:
        return Finding(metrics, "本期未记录步数。可先同步设备的每日总步数。")
    return Finding(
        metrics,
        f"{len(values)} 天有步数记录，共 {fmt(metrics['total'])} 步，"
        f"记录日均 {fmt(metrics['mean'])} 步。",
        ("steps",),
        ("每天取最后一次记录的总步数。",),
    )


def food_diary(data):
    summary = nutrition_stats(data.foods)
    coverage, labels = {}, []
    for key, column in NUTRIENTS.items():
        known = [f for f in data.foods if f.get(column) is not None]
        days = len({f["date"] for f in known})
        missing = len(data.foods) - len(known)
        coverage[key] = {"days": days, "missing_entries": missing}
        if days:
            label, unit = FOOD[key]
            mean = summary["nutrition_daily_mean"][key]
            subtotal = summary["nutrition"][key]
            detail = f"{label}合计 {fmt(subtotal)} {unit}"
            if days > 1:
                detail += f"（{days} 天有值，记录日均 {fmt(mean)} {unit}）"
            elif data.window.days > 1:
                detail += "（仅 1 天）"
            if missing:
                detail += f"，另有 {missing} 条未填"
            labels.append(detail)
    text = (
        "。".join(labels) + "。"
        if labels
        else "本期还没有营养数据。可以先补一餐的份量和营养信息。"
    )
    return Finding(
        dict(summary, coverage=coverage, entries=len(data.foods)),
        text,
        ("diary",),
    )


def protein_per_kg(data):
    weights = {d.isoformat(): value for d, value in data.series("体重").items()}
    by_day = defaultdict(list)
    for meal in data.foods:
        if meal.get("protein") is not None:
            by_day[meal["date"]].append(meal["protein"])
    matched = sorted(by_day.keys() & weights.keys())
    ratios = [ratio(fsum(by_day[d]), weights[d]) for d in matched]
    mean = fmean(ratios) if matched and None not in ratios else None
    text = (
        f"有 {len(matched)} 天同时记录体重和蛋白质，折算后平均为 {fmt(mean)} 克/千克/天。"
        if mean is not None
        else "在同一天记录体重和蛋白质克数，就能换算每公斤体重的摄入量。"
    )
    return Finding(
        {"matched_days": len(matched), "mean_g_per_kg_day": mean},
        text,
        ("protein",),
    )


def recovery_signals(data):
    metrics, labels, refs = {}, [], []
    for measure, unit in RECOVERY.items():
        series = data.series(measure)
        mean = fmean(series.values()) if series else None
        metrics[measure] = {"days": len(series), "mean": mean, "unit": unit}
        if series:
            labels.append(f"{measure}平均 {fmt(mean)} {unit}（{len(series)} 天）")
            if measure == "睡眠时长":
                refs.append("sleep")
                metrics[measure]["days_below_7h"] = sum(v < 7 for v in series.values())
            elif "heart" not in refs:
                refs.append("heart")
    if not labels:
        return Finding(
            metrics,
            "暂无睡眠、静息心率或心率变异性记录。建议先在相近条件下连续记录几天。",
        )
    text = "，".join(labels) + "。"
    notes = []
    if "sleep" in refs:
        text += f"其中睡眠少于 7 小时的有 {metrics['睡眠时长']['days_below_7h']} 天。"
        notes.append("7 小时仅作 18–60 岁健康成人每晚睡眠参考，日记录可能含午睡。")
    if "heart" in refs:
        notes.append("请核对设备和测量条件，单凭心率指标无法判断疲劳或能否加练。")
    return Finding(metrics, text, tuple(refs), tuple(notes))


def weight_trend(data):
    current = data.series("体重")
    previous = data.series("体重", previous=True)
    mean = fmean(current.values()) if current else None
    baseline = fmean(previous.values()) if previous else None
    delta = mean - baseline if current and previous else None
    percent = ratio(delta * 100, baseline) if delta is not None else None
    last = max(current) if current else None
    metrics = {
        "days": len(current),
        "previous_days": len(previous),
        "mean_kg": mean,
        "previous_mean_kg": baseline,
        "delta_kg": delta,
        "change_percent": percent,
        "latest_kg": current.get(last),
        "latest_date": last.isoformat() if last else None,
    }
    if not current:
        return Finding(
            metrics, "这段时间没有体重读数。可在相近时段、相同条件下称重并记录。"
        )
    text = f"最近一次体重为 {fmt(current[last])} kg（{last}），本期 {len(current)} 天平均 {fmt(mean)} kg。"
    if delta is not None:
        comparison = (
            "对照期" if data.window.compare_start else f"此前 {data.window.days} 天"
        )
        text += (
            f"{comparison}有 {len(previous)} 天记录，均值 {fmt(baseline)} kg，"
            f"两期均值变化 {fmt(delta)} kg"
        )
        text += f"（{fmt(percent)}%）。" if percent is not None else "。"
    else:
        text += "上一时段没有体重记录。"
    return Finding(metrics, text, ("weight",))


def timed_activity(data):
    # Duration may also be present on lifting sets. Do not add that time here.
    timed = [
        (i, w)
        for i, w in data.workouts
        if w.get("duration") and not (w.get("sets") or w.get("setDetails"))
    ]
    stats = training_stats(timed)
    minutes = total(w["duration"] for _, w in timed)
    distance = total(w.get("distance") for _, w in timed)
    metrics = {
        "days": stats["training_days"],
        "minutes": minutes,
        "distance_km": distance,
        "intensity_known": False,
    }
    if not timed:
        return Finding(metrics, "没有单独的计时运动记录，力量训练附带的时长未计入。")
    text = f"单独计时的运动共 {metrics['days']} 天，记录时长合计 {fmt(minutes)} 分钟"
    if distance is not None:
        text += f"，已填距离合计 {fmt(distance)} 千米"
    return Finding(
        metrics,
        text + "。",
        ("activity",),
    )


def strength_log(data):
    current, previous = lifting(data.workouts), lifting(data.previous)
    days = len(
        {
            w["date"]
            for _, w in data.workouts
            if (w.get("setDetails") or w.get("sets"))
            and (not data.focus or w["name"] in data.focus)
        }
    )
    names = data.focus or list(current)
    comparisons, lines = {}, []
    for name in names:
        now, before = current.get(name), previous.get(name)
        delta = percent = None
        if now and before and not (now["missing_loads"] or before["missing_loads"]):
            delta = now["volume_kg"] - before["volume_kg"]
            if before["volume_kg"]:
                percent = ratio(delta * 100, before["volume_kg"])
        comparisons[name] = {
            "current": now,
            "previous": before,
            "delta_kg": delta,
            "change_percent": percent,
        }
        if not now:
            lines.append(f"「{display_label(name)}」本期没有力量记录")
            continue
        text = f"「{display_label(name)}」{now['days']} 天共 {now['sets']} 组"
        if now["volume_kg"] is not None:
            text += f"，已知外负荷量 {fmt(now['volume_kg'])} kg"
        if delta is not None:
            comparison = (
                "对照期" if data.window.compare_start else f"前 {data.window.days} 天"
            )
            text += f"，较{comparison}变化 {fmt(delta)} kg"
            if percent is not None:
                text += f"（{fmt(percent)}%）"
        elif not before and not now["missing_loads"]:
            text += "，缺少上一期同名记录"
        else:
            text += "，负重未填全，暂不比较"
        lines.append(text)
    metrics = {"strength_days": days, "exercises": comparisons}
    if not lines:
        return Finding(
            metrics,
            "本期没有力量训练组次。可先记录动作、每组次数和外加重量，自重动作可填 0 kg。",
        )
    if len(data.focus) == 1 and data.focus[0] not in current:
        return Finding(metrics, lines[0] + "，请核对动作名称或补记训练。")
    text = (
        ("" if len(data.focus) == 1 else f"本期有 {days} 天力量训练记录。")
        + "。".join(lines[:3])
        + "。"
    )
    if len(lines) > 3:
        text += f"另有 {len(lines) - 3} 个动作，可指定动作查看。"
    text += "外负荷量按各组重量乘次数累加。"
    return Finding(metrics, text, ("volume", "resistance"))


def comparison_papers(fields):
    papers = ["activity_sleep"] if "睡眠时长" in fields else []
    if set(fields) - {"睡眠时长"}:
        papers.extend(("training_food", "diary"))
    return tuple(papers)


def training_day_comparison(data):
    """Group observed outcome days by logged training presence, not inferred inactivity."""
    offset = timedelta(days=data.lag_days)
    training = {
        day + offset
        for day in data.training_dates
        if data.window.start <= day + offset <= data.window.end
    }
    stats, lines = {}, []
    for key in data.comparison_fields:
        if key == "睡眠时长":
            values = data.series(key)
            label, unit = key, "小时"
        else:
            column = NUTRIENTS[key]
            meals = defaultdict(list)
            for meal in data.foods:
                if meal.get(column) is not None:
                    meals[date.fromisoformat(meal["date"])].append(meal[column])
            values = {day: fsum(v) for day, v in meals.items()}
            label, unit = FOOD[key]
        groups = {}
        means = []
        for name, dates in (
            ("training", values.keys() & training),
            ("unlogged", values.keys() - training),
        ):
            mean = fmean(values[day] for day in dates) if dates else None
            groups[name] = {"days": len(dates), "mean": mean}
            means.append(
                f"{fmt(mean)} {unit}（{len(dates)} 天）"
                if mean is not None
                else "无数据"
            )
        a, b = groups["training"]["mean"], groups["unlogged"]["mean"]
        delta = a - b if a is not None and b is not None else None
        stats[key] = {**groups, "delta": delta, "unit": unit}
        difference = (
            f"差值 {fmt(delta)} {unit}" if delta is not None else "无法计算差值"
        )
        lines.append(
            f"{label}有值日均值分别为 {means[0]} 和 {means[1]}，{difference}。"
        )
    unlogged = data.window.days - len(training)
    day_label = "前一天" if data.lag_days else "当天"
    return Finding(
        {
            "training_days": len(training),
            "unlogged_days": unlogged,
            "series": stats,
            "lag_days": data.lag_days,
        },
        f"按{day_label}的训练记录分组，对应有记录 {len(training)} 天、未记录 {unlogged} 天。"
        + "".join(lines),
        comparison_papers(data.comparison_fields),
        (METHODS["training_day_comparison"].limits,),
    )


def evidence_lookup(data):
    references = {}
    lines = []
    for key in data.evidence_for:
        m = METHODS[key]
        papers = m.papers
        if key == "measured_series" and data.measurements:
            papers = [MEASURED[name][1] for name in data.measurements]
        if key == "recovery_signals" and data.signals:
            papers = ["sleep" if s == "睡眠时长" else "heart" for s in data.signals]
        if key == "personal_baseline" and data.baseline_measures:
            papers = [BASELINE[name][1] for name in data.baseline_measures]
        if key == "training_day_comparison" and data.comparison_fields:
            papers = comparison_papers(data.comparison_fields)
        references.update(dict.fromkeys(papers))
        ids = "、".join(f"PMID {PAPERS[p].pmid}" for p in dict.fromkeys(papers))
        lines.append(
            f"{m.label}。{m.formula}适用范围为{m.population}。{m.limits}（{ids}）"
        )
    return Finding(
        {"methods": list(data.evidence_for)},
        "\n".join(lines) or "请指定要查询的指标，例如 BMI 或训练量。",
        tuple(references),
    )


TOOLS = {
    tool.__name__: tool
    for tool in (
        evidence_lookup,
        training_day_comparison,
        measured_series,
        resting_energy,
        waist_ratios,
        running_pace,
        sleep_dispersion,
        set_effort,
        personal_baseline,
        plan_review,
        goal_review,
        food_diary,
        protein_per_kg,
        recovery_signals,
        weight_trend,
        daily_steps,
        body_mass_index,
        body_fat_log,
        timed_activity,
        strength_log,
    )
}


def run_tools(keys, data):
    """Explicit comparisons use the same calculations on matched calendar days."""
    findings = {key: TOOLS[key](data) for key in keys}
    if not data.window.compare_start:
        return findings
    previous = Snapshot(
        Window(data.window.previous_start, data.window.previous_end),
        foods=data.previous_foods,
        workouts=data.previous,
        readings=data.readings,
        height_cm=data.height_cm,
        birthday=data.birthday,
        gender=data.gender,
        focus=data.focus,
        baseline_measures=data.baseline_measures,
        comparison_fields=data.comparison_fields,
        lag_days=data.lag_days,
        training_dates=data.training_dates,
        measurements=data.measurements,
        signals=data.signals,
        plans=data.plans,
    )
    for key, current in findings.items():
        if key in ("strength_log", "weight_trend", "goal_review"):
            continue  # These tools already compare both periods.
        prior = TOOLS[key](previous)
        findings[key] = Finding(
            {**current.metrics, "previous": prior.metrics},
            current.text + "\n对照期内，" + prior.text,
            tuple(dict.fromkeys(current.papers + prior.papers)),
            tuple(dict.fromkeys(current.notes + prior.notes)),
        )
    return findings
