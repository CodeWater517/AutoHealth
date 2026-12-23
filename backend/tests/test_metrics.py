"""Independent hand-computed expectations for the additional local-only tools."""

from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

import pytest

from app.intelligence import gateway, workflow
from app.intelligence.skills import Window, choose
from app.intelligence.tools import Snapshot, run_tools

DAY = date(2026, 4, 10)
ZONE = "Asia/Shanghai"


@pytest.fixture(autouse=True)
def local(monkeypatch):
    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            return cls(2026, 4, 10, 13, tzinfo=ZoneInfo(ZONE)).astimezone(tz)

    monkeypatch.setattr(workflow, "datetime", Clock)
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("unit", "", ""))
    monkeypatch.setattr(
        gateway, "provider", lambda *a: pytest.fail("external provider")
    )
    monkeypatch.setattr(
        workflow, "search", lambda *a, **kw: pytest.fail("private knowledge looked up")
    )


def add(api, name, ago=0, value=None, **kw):
    data = dict(
        name=name, date=(DAY - timedelta(days=ago)).isoformat(), timezone=ZONE, **kw
    )
    if value is not None:
        data.update(measure=name, amount=value)
    result = api.post(
        "health" if value is not None else "workouts", json={"data": data}
    )
    assert result.is_success, result.text
    return result.json()


def profile(api, birthday="1996-04-10", gender="男", height="180"):
    r = api.put(
        "profile",
        json={
            "data": {
                "name": "私有档案",
                "height_cm": height,
                "gender": gender,
                "birthday": birthday,
                "work_activity": "不应公开",
            },
            "base_version": 0,
        },
    )
    assert r.is_success


def ask(api, text):
    r = api.post("ai/analysis", json={"text": text})
    assert r.is_success, r.text
    assert "私有档案" not in r.text and "不应公开" not in r.text
    return r.json()


@pytest.mark.parametrize(
    ("text", "tools"),
    [
        ("静息代谢", ("resting_energy",)),
        ("估算我的基础代谢率", ("resting_energy",)),
        ("腰身比、腰臀比", ("waist_ratios",)),
        ("最近的睡眠时长波动", ("sleep_dispersion",)),
        ("跑步的平均配速", ("running_pace",)),
        ("深蹲每组 RPE", ("set_effort",)),
        ("卧推主观用力程度和训练量", ("set_effort", "strength_log")),
        ("对比我的个人基线", ("personal_baseline",)),
        ("最近7天睡眠和静息心率与个人基线", ("personal_baseline",)),
        ("上周跑步配速和蛋白质", ("running_pace", "food_diary")),
    ],
)
def test_local_skills(text, tools):
    plan = choose(text, "chat", DAY)
    assert plan.tools == tools
    assert plan.local


def test_do_not_match_free_text_as_ree():
    assert not choose("free time", "chat", DAY).tools


def test_ratios_use_latest_waist_but_latest_common_day_for_hips(api):
    profile(api)
    add(api, "腰围", 0, 90)
    add(api, "腰围", 1, 79, measuredTime="06:00")
    add(api, "腰围", 1, 80, measuredTime="08:00")
    add(api, "臀围", 1, 100)
    add(api, "臀围", 2, 120)
    add(api, "臀围", -1, 77)
    result = ask(api, "腰臀比和腰身比")
    m = result["metrics"]["waist_ratios"]
    assert m["waist_height_ratio"] == 0.5 and m["waist_date"] == str(DAY)
    assert m["waist_hip_ratio"] == 0.8 and m["paired_date"] == "2026-04-09"
    assert m["matched_days"] == 1
    assert result["papers"] == ["anthropometry"]
    assert "风险高" not in result["answer"]


def test_ratios_never_pair_across_days_or_use_deleted_readings(api):
    add(api, "腰围", 0, 90)
    row = add(api, "臀围", 0, 95)
    assert api.delete("health/" + row["id"] + "?base_version=1").is_success
    add(api, "臀围", 1, 100)
    m = ask(api, "腰臀比和腰身比")["metrics"]["waist_ratios"]
    assert m["waist_hip_ratio"] is None and m["waist_height_ratio"] is None
    assert m["matched_days"] == 0


@pytest.mark.parametrize(
    ("sex", "dob", "ago", "expected"),
    [
        ("男", "1996-04-10", 0, 1680),
        ("女", "1996-04-10", 0, 1514),
        ("男", "1996-04-10", 1, 1685),
        ("女", "2007-04-10", 0, 1569),
        ("男", "1947-04-11", 0, 1440),
        ("女", "2007-04-11", 0, None),
        ("男", "1947-04-10", 0, None),
        ("其他", "1996-04-10", 0, None),
        ("不便透露", "1996-04-10", 0, None),
        ("男", "", 0, None),
    ],
)
def test_mifflin_uses_completed_years_on_weight_day_only(api, sex, dob, ago, expected):
    profile(api, dob, sex)
    add(api, "体重", ago, 70)
    result = ask(api, "静息能量消耗")
    m = result["metrics"]["resting_energy"]
    assert m["kcal_per_day"] == expected
    assert "19–78" in result["answer"] and "全天" in result["answer"]
    assert "1996" not in str(result)
    assert result["papers"] == ["mifflin"]
    if expected is not None:
        assert "估算" in result["answer"] and str(expected) in result["answer"]


def test_ree_absence_and_unsupported_population_excludes_estimate(api):
    assert ask(api, "静息代谢")["metrics"]["resting_energy"]["kcal_per_day"] is None
    profile(api, gender="女")
    add(api, "体重", 0, 70)
    for text in (
        "孕期估算我的静息代谢",
        "哺乳期能算基础代谢吗",
        "重病期间的静息能量消耗",
    ):
        result = ask(api, text)
        assert result["tools"] == [] and result["skill"] == "safety"


def test_stdev_requires_two_distinct_days_and_respects_matched_periods(api):
    for ago, hours, time in [
        (0, 3, "05:00"),
        (0, 6, "08:00"),
        (1, 7, None),
        (3, 8, None),
        (7, 9, None),
        (6, 23, None),
    ]:
        add(api, "睡眠时长", ago, hours, measuredTime=time)
    m = ask(api, "本周和上周的睡眠波动")["metrics"]["sleep_dispersion"]
    assert (m["sample_sd_hours"], m["mean_hours"], m["days"]) == (1, 7, 3)
    assert m["previous"]["sample_sd_hours"] is None
    assert m["previous"]["mean_hours"] == 9
    assert m["previous"]["days"] == 1


def test_pace_weights_by_distance_and_excludes_incomplete_rows_and_mixed_sports(api):
    add(api, "跑步", duration=30, distance=5)
    add(api, "跑步", 1, duration=9, distance=1)
    add(api, "跑步", 2, duration=40, distance=0)
    add(api, "跑步", 3, duration=10)
    add(api, "跑步", 4, duration=100, distance=10, sets=5, reps=3)
    add(api, "骑行", duration=30, distance=30)
    add(api, "慢跑", duration=16, distance=2)
    add(api, "户外跑", duration=13)
    m = ask(api, "平均配速")["metrics"]["running_pace"]["activities"]
    assert set(m) == {"跑步", "慢跑", "户外跑"}
    assert m["跑步"]["min_per_km"] == 6.5
    assert (m["跑步"]["matched"], m["跑步"]["excluded"]) == (2, 2)
    assert m["慢跑"]["min_per_km"] == 8
    assert m["户外跑"]["min_per_km"] is None


def test_rpe_does_not_copy_whole_exercise_ratings_into_sets_or_other_lifts(api):
    add(
        api,
        "卧推",
        rpe=7,
        setDetails=[
            {"weight": 50, "reps": 8, "rpe": 0},
            {"weight": 50, "reps": 8, "rpe": 8.5},
            {"weight": 30, "reps": 10},
        ],
    )
    add(api, "卧推", 1, amount=60, sets=5, reps=5, rpe=9)
    add(api, "深蹲", sets=3, reps=5, rpe=10)
    r = ask(api, "卧推 RPE")
    assert r["papers"] == ["effort"]
    m = r["metrics"]["set_effort"]["exercises"]
    assert list(m) == ["卧推"]
    assert m["卧推"] == {
        "set_count": 2,
        "set_median": 4.25,
        "missing_set_rpe": 6,
        "entry_count": 2,
        "entry_median": 8,
    }
    assert "深蹲" not in r["answer"]


def test_personal_reference_ignores_future_missing_and_outside_window(api):
    for ago, n in [(0, 6), (6, 8), (7, 8), (34, 10), (35, 18), (-1, 17)]:
        add(api, "睡眠时长", ago, n)
    add(api, "体重", 1, 70)
    add(api, "步数", 1, 0)
    add(api, "心率变异性", 9, 56)
    result = ask(api, "我的个人基线")
    m = result["metrics"]["personal_baseline"]
    assert (m["baseline_start"], m["baseline_end"]) == ("2026-03-07", "2026-04-03")
    s = m["series"]
    assert s["睡眠时长"]["delta"] == -2 and s["睡眠时长"]["baseline_days"] == 2
    assert s["步数"]["mean"] == 0 and s["步数"]["delta"] is None
    assert s["心率变异性"]["mean"] is None
    assert s["体重"]["baseline_mean"] is None
    narrow = ask(api, "我的睡眠个人基线")
    assert set(narrow["metrics"]["personal_baseline"]["series"]) == {"睡眠时长"}
    assert narrow["papers"] == ["sleep_variation"]
    assert "70" not in narrow["answer"]


@pytest.mark.parametrize(
    "tool",
    [
        "waist_ratios",
        "resting_energy",
        "sleep_dispersion",
        "running_pace",
        "set_effort",
        "personal_baseline",
    ],
)
def test_empty_snapshot_has_no_fabricated_measurements(tool):
    snap = Snapshot(Window(DAY, DAY))
    result = run_tools([tool], snap)[tool]
    assert result.text and result.papers
    assert "达标" not in result.text and "建议增加" not in result.text


@pytest.mark.parametrize(
    ("q", "selected", "paper"),
    [
        ("普通心率", ["心率"], "pulse"),
        ("血氧饱和度", ["血氧饱和度"], "oximetry"),
        ("SpO₂ 和平均心率", ["心率", "血氧饱和度"], "pulse"),
        ("瘦体重", ["瘦体重"], "impedance"),
        ("胸围和臀围", ["胸围", "臀围"], "anthropometry"),
        ("大腿围和上臂围", ["上臂围", "大腿围"], "anthropometry"),
    ],
)
def test_additional_logged_readings_are_exactly_scoped(api, q, selected, paper):
    for name, value in (
        ("心率", 85),
        ("静息心率", 54),
        ("心率变异性", 41),
        ("血氧饱和度", 97),
        ("体重", 76),
        ("瘦体重", 65),
        ("胸围", 99),
        ("臀围", 95),
        ("大腿围", 60),
        ("上臂围", 36),
    ):
        add(api, name, 0, value)
    result = ask(api, q)
    assert result["tools"] == ["measured_series"]
    logs = result["metrics"]["measured_series"]["series"]
    assert list(logs) == selected and paper in result["papers"]
    assert all(logs[m]["days"] == 1 for m in selected)
    assert "静息心率" not in logs and "54 次/分" not in result["answer"]
    assert "正常" not in result["answer"] and "异常" not in result["answer"]


def test_pulse_and_resting_pulse_can_be_requested_separately_together(api):
    add(api, "心率", 0, 85, measuredTime="08:00")
    add(api, "心率", 0, 88, measuredTime="09:00")
    add(api, "心率", 2, 82)
    add(api, "静息心率", 0, 54)
    result = ask(api, "心率和静息心率对比")
    m = result["metrics"]["measured_series"]["series"]["心率"]
    assert m["mean"] == 85 and m["latest"] == 88
    assert result["metrics"]["recovery_signals"]["静息心率"]["mean"] == 54
    assert set(result["papers"]) == {"heart", "pulse"}
    assert ask(api, "心率变异性")["tools"] == ["recovery_signals"]


def test_no_readings_not_considered_zero_or_normal(api):
    result = ask(api, "血氧趋势")
    assert result["metrics"]["measured_series"]["series"]["血氧饱和度"]["mean"] is None
    assert "无" in result["answer"] and "正常" not in result["answer"]
    assert "设备" in result["answer"]


def test_extended_metrics_never_leave_server_even_on_follow_up(api):
    add(api, "心率", 0, 79)
    add(api, "血氧饱和度", 0, 96)
    for text in ("我的血氧呢", "继续"):
        r = api.post("ai/chat", json={"text": text})
        assert "96" in r.text and "79 次/分" not in r.text
    assert all(run["model"] == "local" for run in api.get("ai/runs").json()["runs"])
