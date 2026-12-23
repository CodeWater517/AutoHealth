"""Local calendar windows. Ambiguous explicit ranges never default to seven days."""

import re
from dataclasses import dataclass
from datetime import date, timedelta

from .quantities import chinese_digits


@dataclass(frozen=True)
class Window:
    start: date
    end: date
    compare_start: date | None = None

    def __post_init__(self):
        if not 1 <= self.days <= 366 or self.start.toordinal() <= self.days + 28:
            raise ValueError("Unsupported date range")

    @property
    def days(self):
        return (self.end - self.start).days + 1

    @property
    def previous_start(self):
        return self.compare_start or self.start - timedelta(days=self.days)

    @property
    def previous_end(self):
        return self.previous_start + timedelta(days=self.days - 1)

    def label(self):
        return str(self.start) if self.days == 1 else f"{self.start} 至 {self.end}"


def period(text, today):
    dates = re.findall(r"(?<!\d)\d{4}-\d{2}-\d{2}(?!\d)", text)
    if dates:
        if len(dates) > 2:
            raise ValueError("Ambiguous range")
        start, end = date.fromisoformat(dates[0]), date.fromisoformat(dates[-1])
        if end > today or (
            len(dates) == 2 and not re.search(r"\d\s*(?:至|到|~|—|-)\s*\d{4}-", text)
        ):
            raise ValueError("Unsupported explicit dates")
        return Window(start, end)
    if re.search(r"上个?月", text):
        first = today.replace(day=1)
        last = first - timedelta(days=1)
        if re.search(r"本月|这个?月|比上个?月|和上个?月比", text):
            return Window(
                first, today.replace(day=min(today.day, last.day)), last.replace(day=1)
            )
        return Window(last.replace(day=1), last)
    if re.search(r"本月|这个?月", text):
        return Window(today.replace(day=1), today)
    if "上周" in text or "上星期" in text:
        if any(
            term in text
            for term in (
                "这周",
                "本周",
                "比上周",
                "和上周比",
                "跟上周比",
                "和上周相比",
                "跟上周相比",
            )
        ):
            monday = today - timedelta(days=today.weekday())
            return Window(monday, today, monday - timedelta(days=7))
        end = today - timedelta(days=today.weekday() + 1)
        return Window(end - timedelta(days=6), end)
    if "昨天" in text and any(term in text for term in ("今天", "今日", "比昨天")):
        return Window(today, today, today - timedelta(days=1))
    if "这周" in text or "本周" in text:
        return Window(today - timedelta(days=today.weekday()), today)
    for phrase, offset in (("前天", 2), ("昨天", 1), ("今天", 0), ("今日", 0)):
        if phrase in text:
            day = today - timedelta(days=offset)
            return Window(day, day)
    duration = re.search(
        r"(?:最近|过去|近)\s*([零一二两三四五六七八九十百\d]+)\s*(天|周|星期)", text
    )
    if duration:
        number = re.sub("[零一二两三四五六七八九十百]+", chinese_digits, duration[1])
        if not number.isdecimal() or len(number) > 3:
            raise ValueError("Unsupported duration")
        days = int(number) * (1 if duration[2] == "天" else 7)
        return Window(today - timedelta(days=days - 1), today)
    if "最近" in text:
        return Window(today - timedelta(days=6), today)
