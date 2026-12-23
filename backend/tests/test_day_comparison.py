"""Training-day groupings must tell users what coverage the comparison actually has."""

from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

import pytest
from sqlalchemy import event

from app.intelligence import gateway, workflow
from app.intelligence.skills import choose

DAY = date(2026, 4, 10)
ZONE = "Asia/Shanghai"


@pytest.fixture(autouse=True)
def isolated(monkeypatch):
    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            return cls(2026, 4, 10, 12, tzinfo=ZoneInfo(ZONE)).astimezone(tz)

    monkeypatch.setattr(workflow, "datetime", Clock)
    monkeypatch.setattr(
        gateway, "provider", lambda *a: pytest.fail("external provider")
    )


def add(api, kind, ago, **fields):
    entry = {
        "date": str(DAY - timedelta(days=ago)),
        "timezone": ZONE,
        "name": "合成条目",
        **fields,
    }
    result = api.post(kind, json={"data": entry})
    assert result.is_success
    return result.json()


def comparison(api, text):
    response = api.post("ai/analysis", json={"text": text}).json()
    assert response["tools"] == ["training_day_comparison"]
    assert "因果" in response["answer"] and "未记录" in response["answer"]
    return response["metrics"]["training_day_comparison"], response


@pytest.mark.parametrize(
    "text",
    [
        "训练日和休息日的睡眠",
        "运动和睡眠有什么关系",
        "训练日蛋白质和热量",
        "训练后第二天睡眠对照",
    ],
)
def test_specific_relation_intent_is_always_local(text):
    plan = choose(text, "chat", DAY)
    assert plan.local and plan.tools == ("training_day_comparison",)


def test_grouping_by_workout_dates_not_rows_or_sessions(api):
    for ago in (0, 0, 2):
        add(api, "workouts", ago, duration=30)
    removed = add(api, "workouts", 1, duration=20)
    assert api.delete("workouts/" + removed["id"] + "?base_version=1").is_success
    for ago, hours in ((0, 6), (2, 8), (1, 9), (3, 8), (7, 1)):
        add(api, "health", ago, measure="睡眠时长", amount=hours)
    for ago, protein in ((0, 30), (0, 40), (1, 0), (2, None), (5, 50)):
        add(api, "nutrition", ago, protein=protein, amount=1234)
    m, result = comparison(api, "训练日和休息日相比，睡眠和蛋白质有何差异")
    assert set(result["papers"]) == {"activity_sleep", "training_food", "diary"}
    assert m["training_days"] == 2 and m["unlogged_days"] == 5 and m["lag_days"] == 0
    assert set(m["series"]) == {"睡眠时长", "protein_g"}
    s = m["series"]["睡眠时长"]
    assert s["training"] == {"days": 2, "mean": 7}
    assert s["unlogged"] == {"days": 2, "mean": 8.5}
    assert s["delta"] == -1.5
    p = m["series"]["protein_g"]
    assert p["training"] == {"days": 1, "mean": 70}
    assert p["unlogged"] == {"days": 2, "mean": 25}
    assert p["delta"] == 45
    assert "1234" not in result["answer"]


def test_lag_includes_workout_before_start_and_no_look_ahead(api):
    add(api, "workouts", 7, duration=10)
    add(api, "workouts", 0, duration=10)
    add(api, "health", 6, measure="睡眠时长", amount=5)
    add(api, "health", 0, measure="睡眠时长", amount=8)
    add(api, "health", -1, measure="睡眠时长", amount=20)
    m, result = comparison(api, "训练后第二天睡眠对照")
    assert m["lag_days"] == 1 and m["training_days"] == 1
    assert m["series"]["睡眠时长"]["delta"] == -3
    assert result["papers"] == ["activity_sleep"]


def test_missing_meals_and_rolling_comparison_are_not_imputed(api):
    add(api, "workouts", 7, duration=30)
    add(api, "nutrition", 7, protein=60)
    add(api, "nutrition", 8, protein=70)
    add(api, "nutrition", 0, protein=0)
    m, _ = comparison(api, "这周和上周训练日的蛋白质")
    s = m["series"]["protein_g"]
    assert s["training"] == {"days": 0, "mean": None}
    assert s["unlogged"] == {"days": 1, "mean": 0}
    assert s["delta"] is None
    assert m["previous"]["series"]["protein_g"]["delta"] == -10


def test_sleep_comparison_skips_meals_and_private_workout_data(api, engine):
    queries = []

    def observe(conn, cursor, statement, *args):
        if "FROM records" in statement:
            queries.append(statement.split("FROM records")[0])

    event.listen(engine, "before_cursor_execute", observe)
    try:
        comparison(api, "训练日和休息日的睡眠")
    finally:
        event.remove(engine, "before_cursor_execute", observe)
    assert any(
        "local_date" in columns and "records.data" not in columns for columns in queries
    )
