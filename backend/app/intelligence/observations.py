"""Data contracts shared by local-only calculation tools."""

import re
from dataclasses import dataclass, field
from datetime import date
from math import isfinite

from .skills import Window, private_input


@dataclass
class Snapshot:
    window: Window
    foods: list = field(default_factory=list)
    previous_foods: list = field(default_factory=list)
    workouts: list = field(default_factory=list)
    versions: dict = field(default_factory=dict)
    plans: list = field(default_factory=list)
    goal: tuple[str | None, bool] = (None, False)
    previous: list = field(default_factory=list)
    readings: dict = field(default_factory=dict)
    focus: tuple[str, ...] = ()
    height_cm: float | None = None
    evidence_for: tuple[str, ...] = ()
    birthday: date | None = None
    gender: str | None = None
    baseline_measures: tuple[str, ...] = ()
    measurements: tuple[str, ...] = ()
    signals: tuple[str, ...] = ()
    training_dates: set[date] = field(default_factory=set)
    comparison_fields: tuple[str, ...] = ()
    lag_days: int = 0

    def series(self, measure, *, previous=False):
        start, end = (
            (self.window.previous_start, self.window.previous_end)
            if previous
            else (self.window.start, self.window.end)
        )
        return {
            d: values[measure][2]
            for d, values in self.readings.items()
            if measure in values and start <= d <= end
        }


@dataclass(frozen=True)
class Finding:
    metrics: dict
    text: str
    papers: tuple[str, ...] = ()
    notes: tuple[str, ...] = ()


def fmt(value):
    return f"{value:.2f}".rstrip("0").rstrip(".")


def display_label(name):
    """A user label is data. Keep it from masquerading as prose or a citation."""
    if private_input(name) or re.search(
        r"[\n\r\[\]［］「」\x00-\x1f]|https?://|www\.|doi:|pmid", name, re.IGNORECASE
    ):
        return "自定义名称已隐藏"
    return name


def ratio(numerator, denominator):
    if not denominator:
        return None
    result = numerator / denominator
    return result if isfinite(result) else None
