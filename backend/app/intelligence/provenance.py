"""Corroborate an extracted entry against the owner's words, never model arithmetic."""

import re
from datetime import date, timedelta
from unicodedata import normalize

from .quantities import chinese_digits
from .response import reviewed
from .skills import LIFTS

NUM = r"(?<![-+.\d])(\d{1,10}(?:\.\d+)?)"
CHINESE = re.compile(
    r"[零一二两三四五六七八九十]+(?=组|次|个|分钟|公里|千米|公斤|千克|克|千卡|[、,])"
)
COMMON = {"name", "date"}
WORKOUT = COMMON | {
    "amount",
    "sets",
    "reps",
    "duration",
    "distance",
    "setDetails",
    "rpe",
}
FOOD = COMMON | {"amount", "meal", "protein", "carbs", "fat"}
MEASURE_UNITS = {
    **{m: ("cm", "厘米") for m in ("腰围", "胸围", "臀围", "上臂围", "大腿围")},
    **{m: ("kg", "千克", "公斤") for m in ("体重", "瘦体重")},
    **{m: ("%",) for m in ("体脂率", "血氧饱和度")},
    **{m: ("次/分", "bpm") for m in ("静息心率", "心率")},
    "心率变异性": ("ms", "毫秒"),
    "步数": ("步",),
    "睡眠时长": ("小时", "h"),
}
MOVEMENTS = (*LIFTS, "跑步", "骑行", "游泳", "步行", "爬楼", "快走")


def require(condition):
    if not condition:
        raise ValueError("Unverified proposal")


def source_text(text):
    return re.sub(r"\s+", "", normalize("NFKC", text).lower()).replace("−", "-")


def entry_date(text, today):
    require(
        not re.search(
            r"明天|后天|计划|准备|打算|没有|并未|没做|没练|没跑|没吃|不曾|取消|假设|如果|"
            r"周[一二三四五六日天]|星期|[上下]个?[周月]|[年月]|\d日|前几天|\d+天前|\d/\d|tomorrow",
            text,
        )
    )
    offsets = {"今天": 0, "今日": 0, "昨天": 1, "昨日": 1, "前天": 2}
    days = {today - timedelta(days=v) for k, v in offsets.items() if k in text}
    for value in re.findall(r"(?<!\d)\d{4}-\d{2}-\d{2}(?!\d)", text):
        days.add(date.fromisoformat(value))
    require(len(days) <= 1)
    day = next(iter(days), today)
    require(day <= today)
    return day.isoformat()


def measurement(raw, today):
    """Only a single, explicitly identified measurement and unambiguous unit."""
    found = re.fullmatch(
        r"(?:记录|记下)?(今天|今日|昨天|昨日|前天|\d{4}-\d{2}-\d{2})?"
        r"([一-鿿]+)[:为]?(\d+(?:\.\d+)?)([a-z%/一-鿿]+)[。.]?",
        source_text(raw),
    )
    require(found)
    when, name, number, unit = found.groups()
    name = name.removesuffix("为")
    require(unit in MEASURE_UNITS.get(name, ()))
    return {
        "date": entry_date(when or "", today),
        "name": name,
        "measure": name,
        "amount": float(number),
        "source": "本地解析",
    }


def values(text, pattern):
    return [float(n) for n in re.findall(pattern, text)]


def nutrition(text, data):
    if data.get("meal"):
        require(source_text(data["meal"]) in text)
    for field, label in (
        ("protein", "蛋白质?|protein"),
        ("carbs", "碳水(?:化合物)?|carbs?"),
        ("fat", "脂肪|fat"),
    ):
        if data.get(field) is not None:
            amounts = values(text, rf"(?:{label})[:为]?{NUM}(?:克|g(?![a-z]))")
            amounts += values(text, rf"{NUM}(?:克|g)(?:{label})")
            require(amounts == [data[field]])
    if data.get("amount") is not None:
        require(values(text, NUM + r"(?:千卡|大卡|kcal)") == [data["amount"]])


def workout(text, data):
    require(all(name in data["name"] for name in MOVEMENTS if name in text))
    for key, unit in (
        ("duration", r"(?:分钟|min(?:utes?)?)"),
        ("distance", r"(?:公里|千米|km)"),
    ):
        if data.get(key) is not None:
            require(values(text, NUM + unit) == [data[key]])
    details = data.get("setDetails")
    if not (data.get("sets") or details):
        require(data.get("amount") is None and data.get("rpe") is None)
        return
    counts = values(text, NUM + "组")
    weights = values(text, NUM + r"(?:公斤|千克|kg)")
    raw_reps = re.findall(r"(?<![-+.\d])(\d+(?:[、,]\d+)*)(?:次|个)", text)
    reps = [int(n) for group in raw_reps for n in re.split("[、,]", group)]
    ratings = values(text, "rpe[:为]?" + NUM)
    if not details:
        require(counts == [data["sets"]] and reps == [data["reps"]])
        if data.get("amount") is not None:
            require(weights == [data["amount"]])
        if data.get("rpe") is not None:
            require(ratings == [data["rpe"]])
        return
    # Never turn one observed set into a session of an inferred size.
    require(all(data.get(k) is None for k in ("amount", "reps", "rpe")))
    n = len(details)
    require(counts == [n] or (not counts and len(reps) == n))
    require(
        [s["weight"] for s in details]
        == (weights * n if len(weights) == 1 else weights)
    )
    require([s["reps"] for s in details] == (reps * n if len(reps) == 1 else reps))
    observed = [s.get("rpe") for s in details]
    if any(v is not None for v in observed):
        if "最后一组" in text and len(ratings) == 1:
            require(observed == [None] * (n - 1) + ratings)
        else:
            require(observed == ratings)


def corroborate(kind, raw, data, today):
    require(data.keys() <= (WORKOUT if kind == "workout" else FOOD))
    text = source_text(raw)
    name = data.get("name")
    require(isinstance(name, str) and source_text(name) and source_text(name) in text)
    require(name.strip() == name and "\n" not in name and "\r" not in name)
    day = entry_date(text, today)
    require(data.setdefault("date", day) == day)
    text = CHINESE.sub(chinese_digits, text.replace("最后一组", "末组")).replace(
        "末组", "最后一组"
    )
    if kind == "workout":
        workout(text, data)
    else:
        nutrition(text, data)


def validate_plan(data):
    # A weight in a name, title or free-text goal would bypass the structured
    # load check and be displayed by the existing Android preview.
    for field in (data["title"], data["goal"], *(e["name"] for e in data["exercises"])):
        if field:
            require(reviewed(field, []))
