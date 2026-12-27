"""Corroborate an extracted entry against the owner's words, never model arithmetic."""

import re
from collections import defaultdict
from datetime import date, timedelta
from unicodedata import normalize

from .quantities import chinese_digits
from .response import reviewed
from .skills import LIFTS, named_movements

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
TIMED = ("跑步", "慢跑", "骑行", "游泳", "步行", "爬楼", "快走")
DATE_PATTERN = r"(?<!\d)\d{4}-\d{2}-\d{2}(?!\d)"
RELATIVE = {"今天": 0, "今日": 0, "昨天": 1, "昨日": 1, "昨晚": 1, "前天": 2, "前晚": 2}
PREFIX = rf"(?:记录|记下)?({'|'.join(RELATIVE)}|{DATE_PATTERN})?"
MACROS = {
    "protein": r"蛋白质?|protein",
    "carbs": r"碳水(?:化合物)?|carbs?",
    "fat": r"脂肪|fat",
}
LABEL = "|".join(MACROS.values())
# Consume one whole pair at a time so "蛋白质5克碳水" cannot bind the same
# five grams to both nutrients. The reverse spelling must end the word.
NUTRIENT_PAIR = re.compile(
    rf"({LABEL})[:为]?{NUM}(?:克|g(?={LABEL}|[^a-z]|$))"
    rf"|{NUM}(?:克|g)({LABEL})(?![a-z一-鿿])"
)


def require(condition):
    if not condition:
        raise ValueError("Unverified proposal")


def source_text(text):
    return re.sub(r"\s+", "", normalize("NFKC", text).lower()).replace("−", "-")


def entry_date(text, today):
    require(
        not re.search(
            r"明天|后天|计划|准备|打算|没有|并未|没做|没练|没跑|没吃|不曾|取消|假设|如果|"
            r"周[一二三四五六日天]|星期|[上下]个?[周月]|[年月]|\d日|前几天|[零一二两三四五六七八九十百\d]天前|"
            r"\d[-/]\d|tomorrow|明晚|后晚|后日|明日|上回|上次|前几日|大前天|大前晚",
            re.sub(DATE_PATTERN, "", text),
        )
    )
    days = {today - timedelta(days=v) for k, v in RELATIVE.items() if k in text}
    for value in re.findall(DATE_PATTERN, text):
        days.add(date.fromisoformat(value))
    require(len(days) <= 1)
    day = next(iter(days), today)
    require(day <= today)
    return day.isoformat()


def measurement(raw, today):
    """Only a single, explicitly identified measurement and unambiguous unit."""
    found = re.fullmatch(
        PREFIX + r"([一-鿿]+)[:为]?(\d+(?:\.\d+)?)([a-z%/一-鿿]+)[。.]?",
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


def nutrient_values(text):
    result = defaultdict(list)
    for match in NUTRIENT_PAIR.finditer(text):
        label, value = (match[1], match[2]) if match[1] else (match[4], match[3])
        key = next(k for k, pattern in MACROS.items() if re.fullmatch(pattern, label))
        result[key].append(float(value))
    return result


def local_entry(kind, raw):
    """Parse a single fully specified entry. Corroboration and schema checks still apply."""
    text = re.sub("^" + PREFIX, "", source_text(raw)).removesuffix("。")
    text = CHINESE.sub(chinese_digits, text)
    if kind == "workout":
        match = re.fullmatch(
            rf"([一-鿿]+){NUM}(?:分钟|min)(?:,?{NUM}(?:公里|千米|km))?", text
        )
        if match:
            require(match[1] in TIMED)
            data = {"name": match[1], "duration": float(match[2])}
            if match[3]:
                data["distance"] = float(match[3])
            return data
        match = re.fullmatch(
            rf"([一-鿿]+)(?:{NUM}(?:千克|公斤|kg),?)?"
            r"(\d+)(?:组,?(?:每组|×)?(\d+)次|[×x*](\d+)(?:次)?)",
            text,
        )
        require(match and match[1] in LIFTS)
        data = {
            "name": match[1],
            "sets": int(match[3]),
            "reps": int(match[4] or match[5]),
        }
        if match[2] is not None:
            data["amount"] = float(match[2])
        return data
    require(kind == "nutrition")
    meal = re.match(
        rf"(早餐|午餐|晚餐|加餐|夜宵)([一-鿿]{{1,40}}?)(?=,|热量|{LABEL}|\d)", text
    )
    require(meal)
    data = {"meal": meal[1], "name": meal[2]}
    body = text[meal.end() :]
    calories = re.compile(rf"(?:热量[:为]?)?{NUM}(?:千卡|大卡|kcal)")
    remainder = NUTRIENT_PAIR.sub("", calories.sub("", body))
    require(not remainder.strip(","))
    for field, amounts in nutrient_values(body).items():
        require(len(amounts) == 1)
        data[field] = amounts[0]
    kcal = values(body, calories)
    if kcal:
        require(len(kcal) == 1)
        data["amount"] = kcal[0]
    require(data.keys() - {"meal", "name"})
    return data


def nutrition(text, data):
    require(not re.search(r"另有|另外|还有|另加|以及|分别|和.+各", text))
    if data.get("meal"):
        require(source_text(data["meal"]) in text)
    amounts = nutrient_values(text)
    for field in MACROS:
        if data.get(field) is not None:
            require(amounts[field] == [data[field]])
    if data.get("amount") is not None:
        require(values(text, NUM + r"(?:千卡|大卡|kcal)") == [data["amount"]])


def workout(text, data):
    movements = named_movements(text, TIMED)
    require(
        len(movements) <= 1
        and all(name in source_text(data["name"]) for name in movements)
    )
    text = re.sub(
        r"(?<![-+.\d])(\d{1,3})[x×*](\d{1,5})(?:次)?(?=$|[，,。.]|rpe)",
        r"\1组\2次",
        text,
    )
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
            require("最后一组" not in text and ratings == [data["rpe"]])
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


def validate_plan(data, *, generated=True):
    # A weight in a name, title or free-text goal would bypass the structured
    # load check and be displayed by the existing Android preview.
    for field in (data["title"], data["goal"], *(e["name"] for e in data["exercises"])):
        if field:
            require(not re.search(r"[\x00-\x1f\\]|忍.{0,4}[疼痛]|带痛|强忍", field))
            require(reviewed(field, []))
    if generated:
        # Output-size limits only. They do not define safe or recommended
        # exercise doses, or restrict manual records or exact historical copies.
        by_name = defaultdict(int)
        for exercise in data["exercises"]:
            by_name[source_text(exercise["name"])] += exercise["sets"]
            require(exercise["reps"] <= 20)
        require(max(by_name.values()) <= 5 and sum(by_name.values()) <= 20)
