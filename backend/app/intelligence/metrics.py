"""Single-owner descriptive measures. No imputations, classifications or scores."""

from collections import defaultdict
from datetime import timedelta
from statistics import fmean, median, stdev

from ..analytics import total
from .evidence import METHODS
from .observations import Finding, Snapshot, display_label, fmt, ratio

BASELINE_DAYS = 28
BASELINE = {
    "睡眠时长": ("小时", "sleep_variation"),
    "静息心率": ("次/分", "heart"),
    "心率变异性": ("ms", "heart"),
    "体重": ("kg", "weight"),
    "步数": ("步", "steps"),
}
RUN_NAMES = frozenset(
    (
        "跑步",
        "跑步机",
        "慢跑",
        "户外跑",
        "晨跑",
        "夜跑",
        "长跑",
        "路跑",
        "越野跑",
        "跑步机跑步",
        "run",
        "running",
    )
)


def waist_ratios(data: Snapshot):
    waists, hips = data.series("腰围"), data.series("臀围")
    common = waists.keys() & hips.keys()
    last, paired = max(waists, default=None), max(common, default=None)
    height_ratio = ratio(waists[last], data.height_cm) if last else None
    hip_ratio = ratio(waists[paired], hips[paired]) if paired else None
    metrics = {
        "waist_date": last.isoformat() if last else None,
        "paired_date": paired.isoformat() if paired else None,
        "matched_days": len(common),
        "waist_height_ratio": height_ratio,
        "waist_hip_ratio": hip_ratio,
    }
    lines = [f"{last} 腰围 {fmt(waists[last])} cm。" if last else "缺少腰围记录。"]
    lines.append(
        f"腰身比为 {height_ratio:.3f}。"
        if height_ratio is not None
        else "腰身比需要腰围和档案身高。"
    )
    lines.append(
        f"{paired} 同日腰臀比为 {hip_ratio:.3f}。"
        if hip_ratio is not None
        else "没有同日腰臀围配对读数。"
    )
    return Finding(
        metrics, "".join(lines), ("anthropometry",), (METHODS["waist_ratios"].limits,)
    )


def resting_energy(data: Snapshot):
    weights = data.series("体重")
    day = max(weights, default=None)
    offset = {"男": 5, "女": -161}.get(data.gender)
    birth = data.birthday
    value = None
    if day and birth and offset is not None and data.height_cm:
        age = day.year - birth.year - ((day.month, day.day) < (birth.month, birth.day))
        if 19 <= age <= 78:
            estimate = 10 * weights[day] + 6.25 * data.height_cm - 5 * age + offset
            if estimate > 0:
                value = estimate
    metrics = {
        "kcal_per_day": value,
        "weight_date": str(day) if day else None,
        "estimated": value is not None,
    }
    text = (
        f"按 {day} 体重和档案{data.gender}性公式，Mifflin–St Jeor 估算静息能量消耗约 {fmt(value)} kcal/天。"
        if value is not None
        else "无法估算，请核对本期体重、身高、生日、年龄范围和档案是否适用原方程。"
    )
    return Finding(
        metrics,
        text,
        ("mifflin",),
        (
            "原研究为 19–78 岁健康成人，请确认方程分组适用。结果有个体误差，不是实测基础代谢、全天消耗或摄入目标。",
        ),
    )


def sleep_dispersion(data: Snapshot):
    hours = list(data.series("睡眠时长").values())
    mean = fmean(hours) if hours else None
    sd = stdev(hours) if len(hours) > 1 else None
    text = (
        f"睡眠时长有 {len(hours)} 天记录，均值 {fmt(mean)} 小时，日间样本标准差 {fmt(sd)} 小时。"
        if sd is not None
        else "睡眠时长不足两个不同记录日，无法比较波动。"
    )
    return Finding(
        {"days": len(hours), "sample_sd_hours": sd, "mean_hours": mean},
        text,
        ("sleep_variation",),
        (METHODS["sleep_dispersion"].limits,),
    )


def running_pace(data: Snapshot):
    groups = defaultdict(list)
    for _, row in data.workouts:
        if row.get("sets") or row.get("setDetails"):
            continue
        if row["name"].lower() in RUN_NAMES:
            groups[row["name"]].append(row)
    stats, lines = {}, []
    for name, group in groups.items():
        paired = [w for w in group if w.get("duration") and w.get("distance")]
        minutes = total(w["duration"] for w in paired)
        km = total(w["distance"] for w in paired)
        pace = ratio(minutes, km) if paired else None
        excluded = len(group) - len(paired)
        stats[name] = {
            "matched": len(paired),
            "excluded": excluded,
            "minutes": minutes,
            "distance_km": km,
            "min_per_km": pace,
        }
        label = f"{fmt(pace)} 分钟/千米" if pace is not None else "配对数据不足"
        lines.append(
            f"{display_label(name)}配速为 {label}（配对 {len(paired)} 条，排除 {excluded} 条）。"
        )
    return Finding(
        {"activities": stats},
        "".join(lines) or "暂无可识别的跑步记录，请同步用时和距离。",
        ("pace",),
        ("按同名跑步的配对总用时除以总距离，暂停和路况会影响比较。",),
    )


def set_effort(data: Snapshot):
    groups = defaultdict(list)
    for _, row in data.workouts:
        if (row.get("sets") or row.get("setDetails")) and (
            not data.focus or row["name"] in data.focus
        ):
            groups[row["name"]].append(row)
    stats, lines = {}, []
    for name, group in groups.items():
        ratings = [
            s["rpe"]
            for w in group
            for s in w.get("setDetails", ())
            if s.get("rpe") is not None
        ]
        entries = [w["rpe"] for w in group if w.get("rpe") is not None]
        sets = sum(len(w.get("setDetails", ())) or w["sets"] for w in group)
        stats[name] = {
            "set_count": len(ratings),
            "set_median": median(ratings) if ratings else None,
            "missing_set_rpe": sets - len(ratings),
            "entry_count": len(entries),
            "entry_median": median(entries) if entries else None,
        }
        sets_text = (
            f"{len(ratings)} 组 RPE 中位数 {fmt(median(ratings))}"
            if ratings
            else "没有逐组 RPE"
        )
        entry_text = (
            f"{len(entries)} 条整项 RPE 中位数 {fmt(median(entries))}"
            if entries
            else "没有整项 RPE"
        )
        lines.append(f"「{display_label(name)}」{sets_text}，{entry_text}。")
    return Finding(
        {"exercises": stats},
        "".join(lines[:3]) or "没有对应的力量训练记录。",
        ("effort",),
        (METHODS["set_effort"].limits,),
    )


def personal_baseline(data: Snapshot):
    start = data.window.start - timedelta(days=BASELINE_DAYS)
    end = data.window.start - timedelta(days=1)
    series, lines, papers = {}, [], []
    for measure in data.baseline_measures or BASELINE:
        unit, paper = BASELINE[measure]
        current = data.series(measure)
        observed = [
            v[measure][2]
            for day, v in data.readings.items()
            if start <= day <= end and measure in v
        ]
        mean = fmean(current.values()) if current else None
        baseline = fmean(observed) if observed else None
        delta = mean - baseline if current and len(observed) >= 2 else None
        series[measure] = {
            "unit": unit,
            "days": len(current),
            "mean": mean,
            "baseline_days": len(observed),
            "baseline_mean": baseline,
            "delta": delta,
        }
        if paper not in papers:
            papers.append(paper)
        if mean is None and baseline is None:
            continue
        now = f"{fmt(mean)} {unit}" if mean is not None else "无记录"
        old = f"{fmt(baseline)} {unit}" if baseline is not None else "无记录"
        diff = f"差值 {fmt(delta)} {unit}" if delta is not None else "可比数据不足"
        lines.append(
            f"{measure}本期 {now}（{len(current)} 天），基线 {old}（{len(observed)} 天），{diff}。"
        )
    return Finding(
        {"baseline_start": str(start), "baseline_end": str(end), "series": series},
        f"个人基线取 {start} 至 {end} 的有值日均值。"
        + ("".join(lines) or "暂无可回顾的测量记录。"),
        tuple(papers),
        ("数据缺口、设备和测量时间变化会影响比较。观察窗口不代表医学阈值。",),
    )


MEASURED = {
    "心率": ("次/分", "pulse"),
    "血氧饱和度": ("%", "oximetry"),
    "瘦体重": ("kg", "impedance"),
    **{k: ("cm", "anthropometry") for k in ("胸围", "臀围", "上臂围", "大腿围")},
}


def measured_series(data: Snapshot):
    result, lines, refs = {}, [], []
    for name in data.measurements:
        unit, paper = MEASURED[name]
        values = data.series(name)
        last = max(values, default=None)
        mean = fmean(values.values()) if values else None
        result[name] = {
            "days": len(values),
            "mean": mean,
            "unit": unit,
            "latest": values.get(last),
            "latest_date": str(last) if last else None,
        }
        if last is not None:
            lines.append(
                f"{name}最近一次为 {fmt(values[last])} {unit}（{last}），{len(values)} 天记录均值 {fmt(mean)} {unit}。"
            )
        else:
            lines.append(f"暂无{name}记录。")
        if paper not in refs:
            refs.append(paper)
    notes = ["测量时间、设备和方法会影响比较。"]
    if "oximetry" in refs:
        notes.append("血氧读数不能单独排除健康问题。如有不适请及时就医。")
    if "pulse" in refs:
        notes.append("普通心率和静息心率分别统计。")
    return Finding({"series": result}, "".join(lines), tuple(refs), tuple(notes))
