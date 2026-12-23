"""Local goal routing and disabled memory boundary."""

import json
from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from app.intelligence import gateway, workflow
from app.schemas import SINGLETONS


@pytest.fixture(autouse=True)
def no_egress(monkeypatch):
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("fake", "", ""))

    def reject(*a, **kw):
        raise RuntimeError("unnecessary external call")

    monkeypatch.setattr(gateway, "generate", reject)
    monkeypatch.setattr(workflow, "search", reject)


def ask(api, text="我的目标进展"):
    r = api.post("ai/analysis", json={"text": text})
    assert r.is_success, r.text
    return r.json()


def turn(api, text):
    r = api.post("ai/chat", json={"text": text})
    event = json.loads(r.text.splitlines()[-2][6:])
    assert "result" in event, r.text
    return event["result"]


@pytest.mark.parametrize(
    ("goal", "tool", "action"),
    [
        ("增肌", "strength_log", "record_sets"),
        ("体能提升", "timed_activity", "record_duration"),
        ("维持体重", "weight_trend", "record_weight"),
    ],
)
def test_current_goal_uses_android_vocabulary_and_only_matching_data(
    api, goal, tool, action
):
    assert api.post(
        "goals", json={"data": {"goal": goal, "adopted_goal": "早期私人目标"}}
    ).is_success
    before = api.get("export").json()
    r = ask(api)
    assert r["tools"] == ["goal_review", tool]
    m = r["metrics"]["goal_review"]
    assert m["goal"] == goal and m["next_action"] == action and not m["adopted"]
    assert "早期私人" not in str(r)
    assert "monitoring" in r["papers"]
    assert turn(api, "给我一个记录计划")["tools"] == r["tools"]
    assert api.get("ai/runs").json()["runs"][0]["model"] == "local"
    assert api.get("export").json()["records"] == before["records"]


def test_follow_up_reloads_changed_goal_and_avoids_expired_topic(api):
    assert api.post("goals", json={"data": {"goal": "增肌"}}).is_success
    first = turn(api, "我的目标进展")
    assert first["tools"] == ["goal_review", "strength_log"]
    assert api.put(
        "goals/" + SINGLETONS["goal"],
        json={
            "data": {"goal": "维持体重", "adopted_goal": "维持体重"},
            "base_version": 1,
        },
    ).is_success
    data = {
        "name": "体重",
        "measure": "体重",
        "amount": 75,
        "date": str(datetime.now(ZoneInfo("Asia/Shanghai")).date()),
        "timezone": "Asia/Shanghai",
    }
    assert api.post("health", json={"data": data}).is_success
    second = turn(api, "继续")
    assert second["follow_up"] and second["tools"] == ["goal_review", "weight_trend"]
    assert "75 kg" in second["answer"] and "增肌" not in second["answer"]
    assert ask(api)["metrics"]["goal_review"]["adopted"]


def test_unknown_goal_does_not_leak_custom_values_or_infer_target(api):
    for i in range(2):
        result = ask(api)
        assert result["tools"] == ["goal_review"]
        assert result["metrics"]["goal_review"]["next_action"] == "clarify_goal"
        assert "私人" not in str(result)
        if i == 0:
            assert api.post(
                "goals", json={"data": {"goal": "私人内容：虚构每日目标"}}
            ).is_success


def test_long_term_memory_disabled_and_not_written_by_analysis_or_chat(api):
    status = api.get("ai/status").json()
    assert status.get("long_term_memory") == {"enabled": False, "version": 1}
    assert ask(api, "体重")["tools"] == ["weight_trend"]
    turn(api, "体重")
    assert {
        row["category"] for row in api.get("export").json()["intelligence"]["items"]
    } == {"chat", "run"}


def test_memory_contract_requires_owner_scoped_data_and_rejects_writes():
    from app.memory import DisabledMemory, MemoryPort, Scope

    store = DisabledMemory()
    assert isinstance(store, MemoryPort)
    scope = Scope(owner_id=1, purpose="coach")
    assert store.recall(scope, limit=3) == ()
    for owner in (0, -1, True):
        with pytest.raises(ValueError):
            Scope(owner_id=owner, purpose="coach")
    with pytest.raises(ValueError):
        store.recall(scope, limit=100000)
    with pytest.raises(PermissionError):
        store.remember(scope, key="preference", value="synthetic", approval_id=None)
    with pytest.raises(PermissionError):
        store.forget(scope, key="preference", approval_id=None)
    assert store.recall(scope) == ()
