"""Local plan templates, explicit approvals, observation windows and owner feedback."""

import json
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from uuid import uuid4
from zoneinfo import ZoneInfo

import pytest

from app import intelligence
from app.intelligence import gateway, workflow

ZONE = "Asia/Shanghai"
SQUAT = {"name": "深蹲", "sets": 2, "reps": 8, "amount": 60}
PRESS = {
    "name": "卧推",
    "setDetails": [
        {"weight": 50, "reps": 8},
        {"weight": 50, "reps": 8},
        {"weight": 55, "reps": 6},
    ],
}
TEMPLATE = {"text": "按最近一次卧推记录生成计划", "kind": "plan"}


@pytest.fixture(autouse=True)
def clock(monkeypatch):
    class Time(datetime):
        current = datetime(2026, 4, 1, 12, tzinfo=ZoneInfo(ZONE))

        @classmethod
        def now(cls, tz=None):
            return cls.current.astimezone(tz)

    monkeypatch.setattr(intelligence, "datetime", Time)
    monkeypatch.setattr(workflow, "datetime", Time)
    monkeypatch.setattr(gateway, "enabled", lambda *a: False)
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **kw: pytest.fail("model called")
    )
    monkeypatch.setattr(workflow, "search", lambda *a, **kw: pytest.fail("retrieval"))
    return Time


def workout(api, data, day="2026-04-01", **extra):
    row = api.post(
        "workouts", json={"data": dict(data, date=day, timezone=ZONE, **extra)}
    )
    assert row.status_code == 200, row.text
    return row.json()


def proposal(api, **options):
    r = api.post("ai/parse", json=dict(TEMPLATE, **options))
    assert r.is_success, r.text
    return r.json()


def accept(api, p):
    r = api.post("ai/confirm", json={"id": p["id"], "accept": True})
    assert r.status_code == 200, r.text
    return r.json()


def review(api, text="我的训练计划执行情况"):
    r = api.post("ai/analysis", json={"text": text})
    assert r.status_code == 200, r.text
    result = r.json()
    assert result["tools"] == ["plan_review"]
    assert "monitoring" in result["papers"]
    return result


def feedback(api, identifier, experience="on_track", **fields):
    payload = dict(
        {
            "experience": experience,
            "confirmed": True,
            "op_id": str(uuid4()),
            "base_version": 0,
        },
        **fields,
    )
    return api.post(f"ai/interventions/{identifier}/feedback", json=payload)


def test_offline_template_expands_only_observed_sets_and_preserves_source(api):
    workout(api, SQUAT)
    workout(api, dict(PRESS, notes="隐私备注"))
    workout(api, dict(PRESS, setDetails=[{"weight": 200, "reps": 6}]), "2026-04-02")
    p = proposal(api)
    assert "隐私备注" not in json.dumps(p, ensure_ascii=False)
    assert p["status"] == "pending" and p["data"]["exercises"] == [
        {"name": "卧推", "sets": 2, "reps": 8, "weight": 50},
        {"name": "卧推", "sets": 1, "reps": 6, "weight": 55},
    ]
    assert p["references"][0]["pmid"] == 41843416
    assert api.get("plans").json() == []
    assert api.get("ai/interventions").json()["interventions"] == []
    r = accept(api, p)
    assert accept(api, p) == r
    assert [v["id"] for v in api.get("plans").json()] == [r["record_id"]]
    assert len(api.get("ai/interventions").json()["interventions"]) == 1


def test_same_session_can_repeat_group_but_not_a_different_session(api):
    session = str(uuid4())
    workout(api, PRESS, sessionId=session)
    workout(api, SQUAT, sessionId=session)
    workout(api, dict(SQUAT, name="划船"), "2026-03-31", sessionId=str(uuid4()))
    p = proposal(api, text="复用最近一次训练生成计划")
    assert {v["name"] for v in p["data"]["exercises"]} == {"卧推", "深蹲"}
    assert api.post("ai/confirm", json={"id": p["id"], "accept": False}).is_success
    assert not api.get("plans").json()


@pytest.mark.parametrize(
    "scenario",
    [
        "missing",
        "old",
        "ambiguous",
        "wrong_lift",
        "missing_weight",
        "deleted",
        "cardio",
    ],
)
def test_no_invented_template_or_unselected_lift(api, scenario):
    if scenario == "old":
        workout(api, PRESS, "2026-03-18")
    if scenario == "ambiguous":
        workout(api, PRESS)
        workout(api, PRESS)
    if scenario == "wrong_lift":
        workout(api, SQUAT)
    if scenario == "missing_weight":
        workout(api, {"name": "卧推", "sets": 2, "reps": 5})
    if scenario == "deleted":
        row = workout(api, PRESS)
        api.delete("workouts/" + row["id"] + "?base_version=1")
    if scenario == "cardio":
        workout(api, {"name": "卧推", "duration": 45})
    assert api.post("ai/parse", json=TEMPLATE).status_code == 422
    assert not api.get("ai/history").json()["proposals"]


def test_confirmation_rejects_changed_source_even_if_same_load_still_exists(api):
    row = workout(api, PRESS)
    p = proposal(api)
    assert api.put(
        "workouts/" + row["id"],
        json={"base_version": 1, "data": dict(row["data"], notes="已更新")},
    ).is_success
    assert (
        api.post("ai/confirm", json={"id": p["id"], "accept": True}).status_code == 409
    )
    assert not api.get("plans").json()


def test_active_manual_plan_review_does_not_award_completion_or_include_other_lifts(
    api,
):
    assert review(api)["metrics"]["plan_review"]["plans"] == []
    active = {
        "title": "基础计划",
        "goal": "复习",
        "status": "active",
        "exercises": [
            {"name": "深蹲", "sets": 3, "reps": 8},
            {"name": "引体", "sets": 3, "reps": 6},
        ],
    }
    identifier = api.post("plans", json={"data": active}).json()["id"]
    for status in ("archived", "draft"):
        assert api.post(
            "plans", json={"data": dict(active, status=status, title=status)}
        ).is_success
    workout(api, SQUAT)
    workout(api, PRESS)
    workout(api, dict(SQUAT, name="深蹲机"))
    result = review(api)
    (plan,) = result["metrics"]["plan_review"]["plans"]
    assert plan["record_id"] == identifier
    assert plan["exercises"]["深蹲"] == {
        "template_sets": 3,
        "days": 1,
        "logged_sets": 2,
        "known_volume_kg": 960,
        "missing_loads": 0,
    }
    assert plan["exercises"]["引体"]["known_volume_kg"] is None
    assert plan["exercises"]["引体"]["logged_sets"] == 0
    assert plan["next_action"] == "verify_log"
    assert "按计划中的动作名称汇总训练记录" in result["answer"]
    assert "引体没有同名记录" in result["answer"]
    assert "未完成" not in result["answer"] and "完成率" not in result["answer"]
    assert "深蹲机" not in result["answer"] and "卧推" not in result["answer"]
    assert not api.get("ai/history").json()["proposals"]


def test_approval_to_weekly_review_to_feedback_to_next_review(api, clock):
    workout(api, PRESS)
    r = accept(api, proposal(api))
    identifier = r["record_id"]
    (item,) = api.get("ai/interventions").json()["interventions"]
    assert item["review"]["phase"] == "observing" and item["after"] is None
    assert item["review"]["start"] == "2026-04-02"
    assert item["review"]["end"] == "2026-04-08"
    assert item["review"]["exercises"]["卧推"]["logged_sets"] == 0
    workout(api, PRESS, "2026-04-02")
    workout(api, SQUAT, "2026-04-03")
    workout(api, PRESS, "2026-04-09")
    clock.current += timedelta(days=7)
    (item,) = api.get("ai/interventions").json()["interventions"]
    assert item["review"]["phase"] == "last_day" and item["after"]["training_days"] == 2
    assert item["review"]["exercises"]["卧推"]["logged_sets"] == 3
    assert item["review"]["exercises"]["卧推"]["template_sets"] == 3
    clock.current += timedelta(days=1)
    (item,) = api.get("ai/interventions").json()["interventions"]
    assert item["review"]["phase"] == "complete"
    assert item["review"]["next_action"] == "ask_feedback"
    cursor = api.get("export").json()["cursor"]
    op = str(uuid4())
    before = feedback(api, identifier, "too_hard", op_id=op, confirmed=False)
    assert before.status_code == 422
    assert api.get("ai/interventions").json()["interventions"][0]["feedback"] == []
    first = feedback(api, identifier, "too_hard", op_id=op)
    assert first.status_code == 200 and first.json()["version"] == 1
    assert feedback(api, identifier, "too_hard", op_id=op).json() == first.json()
    assert feedback(api, identifier, "on_track", op_id=op).status_code == 409
    assert feedback(api, identifier, "too_easy").status_code == 409
    r = review(api)
    assert r["metrics"]["plan_review"]["plans"][0]["next_action"] == "discuss_barriers"
    assert "困难" in r["answer"]
    assert feedback(api, identifier, "on_track", base_version=1).is_success
    (item,) = api.get("ai/interventions").json()["interventions"]
    assert item["review"]["next_action"] == "compare_next_week"
    assert [x["experience"] for x in item["feedback"]] == ["too_hard", "on_track"]
    assert api.get("export").json()["cursor"] == cursor
    assert len(api.get("plans").json()) == 1


@pytest.mark.parametrize("value", [False, 0, 1, "true", None])
def test_feedback_is_explicit_and_strict(api, value):
    assert feedback(api, str(uuid4()), confirmed=value).status_code == 422


def test_feedback_retries_discomfort_and_current_plan_status(api, monkeypatch):
    assert feedback(api, str(uuid4())).status_code == 404
    workout(api, PRESS)
    p = accept(api, proposal(api))
    identifier = p["record_id"]
    op = str(uuid4())
    with ThreadPoolExecutor(max_workers=3) as pool:
        results = list(
            pool.map(
                lambda _: feedback(api, identifier, "discomfort", op_id=op), range(3)
            )
        )
    assert [r.status_code for r in results] == [200] * 3
    assert len(api.get("ai/interventions").json()["interventions"][0]["feedback"]) == 1
    r = review(api)
    assert r["metrics"]["plan_review"]["plans"][0]["next_action"] == "pause_and_consult"
    assert "暂停" in r["answer"]
    assert api.post("ai/parse", json=TEMPLATE).status_code == 422
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    assert (
        api.post(
            "ai/parse", json={"text": "请安排下周计划", "kind": "plan"}
        ).status_code
        == 422
    )
    assert api.delete("plans/" + identifier + "?base_version=1").is_success
    assert not review(api)["metrics"]["plan_review"]["plans"]
    assert (
        api.get("ai/interventions").json()["interventions"][0]["review"][
            "current_status"
        ]
        == "deleted"
    )
    assert feedback(api, identifier, base_version=1).status_code == 409


def test_manual_edit_keeps_feedback_only_on_original_plan_snapshot(api):
    workout(api, PRESS)
    p = accept(api, proposal(api))
    identifier = p["record_id"]
    assert feedback(api, identifier, "discomfort").is_success
    assert api.post("ai/parse", json=TEMPLATE).status_code == 422

    edited = dict(p["data"], goal="核对动作质量")
    assert api.put(
        f"plans/{identifier}", json={"data": edited, "base_version": 1}
    ).is_success
    current = review(api)["metrics"]["plan_review"]["plans"][0]
    assert current["feedback_version"] == 0 and current["next_action"] == "ask_feedback"
    old = api.get("ai/interventions").json()["interventions"][0]
    assert old["review"]["current_status"] == "modified"
    assert old["feedback"][0]["experience"] == "discomfort"
    assert feedback(api, identifier, base_version=1).status_code == 409
    assert api.post("ai/parse", json=TEMPLATE).json()["status"] == "pending"


def test_feedback_after_preview_invalidates_pending_confirmation(api):
    workout(api, PRESS)
    first = accept(api, proposal(api))
    next_draft = proposal(api)
    assert feedback(api, first["record_id"], "discomfort").is_success
    decision = {"id": next_draft["id"], "accept": True}
    assert api.post("ai/confirm", json=decision).status_code == 409
    assert len(api.get("plans").json()) == 1
    assert api.post("ai/confirm", json=dict(decision, accept=False)).is_success


@pytest.mark.parametrize("same_session", [True, False])
def test_a_new_set_or_competing_session_requires_a_new_template_preview(
    api, same_session
):
    session_id = str(uuid4())
    workout(api, PRESS, sessionId=session_id)
    p = proposal(api)
    workout(api, PRESS, sessionId=session_id if same_session else str(uuid4()))
    assert (
        api.post("ai/confirm", json={"id": p["id"], "accept": True}).status_code == 409
    )
    assert not api.get("plans").json()
    assert api.post("ai/confirm", json={"id": p["id"], "accept": False}).is_success


@pytest.mark.parametrize(
    ("logged", "asked"),
    [
        ("卧推", "哑铃卧推"),
        ("卧推", "上斜哑铃卧推"),
        ("硬拉", "罗马尼亚硬拉"),
        ("深蹲", "深蹲机"),
        ("卧推", "杠铃 卧推"),
        ("划船", "坐姿划船"),
        ("推举", "单臂壶铃推举"),
    ],
)
def test_unobserved_equipment_variants_do_not_borrow_a_shorter_name(api, logged, asked):
    workout(api, dict(PRESS, name=logged))
    analysis = api.post("ai/analysis", json={"text": asked + "训练量"}).json()
    exercises = analysis["metrics"]["strength_log"]["exercises"]
    assert list(exercises) == [asked]
    assert exercises[asked]["current"] is None
    assert (
        api.post(
            "ai/parse",
            json={"kind": "plan", "text": "按最近一次" + asked + "记录生成计划"},
        ).status_code
        == 422
    )
    assert not api.get("ai/history").json()["proposals"]


def test_explicit_short_and_qualified_names_keep_separate_observations(api):
    session_id = str(uuid4())
    workout(api, PRESS, sessionId=session_id)
    workout(api, dict(SQUAT, name="哑铃卧推", amount=12), sessionId=session_id)
    q = "比较卧推和哑铃卧推的训练量"
    analysis = api.post("ai/analysis", json={"text": q}).json()
    exercises = analysis["metrics"]["strength_log"]["exercises"]
    assert set(exercises) == {"卧推", "哑铃卧推"}
    assert exercises["卧推"]["current"]["volume_kg"] == 1130
    assert exercises["哑铃卧推"]["current"]["volume_kg"] == 192
    p = proposal(api, text="按最近一次卧推和哑铃卧推记录生成计划")
    assert {e["name"] for e in p["data"]["exercises"]} == set(exercises)
    assert accept(api, p)["status"] == "accepted"
