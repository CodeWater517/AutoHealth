import json
from uuid import uuid4

import pytest


@pytest.fixture(autouse=True)
def isolate_provider(monkeypatch):
    from app.intelligence import gateway

    monkeypatch.setattr(gateway, "find_spec", lambda name: True)
    monkeypatch.setenv("AI_MODEL", "unit-test")
    monkeypatch.setenv("AI_API_KEY", "synthetic")
    for key in (
        "AI_EMBED_MODEL",
        "AI_BASE_URL",
        "AI_ALT_MODEL",
        "AI_ALT_BASE_URL",
        "AI_ALT_API_KEY",
    ):
        monkeypatch.delenv(key, raising=False)


def question(**params):
    return dict(text="今天卧推三组", **params)


def test_ai_disabled_and_private(client, api, monkeypatch):
    monkeypatch.delenv("AI_MODEL", raising=False)
    assert api.post("ai/chat", json=question()).status_code == 503
    assert api.get("ai/status").json()["enabled"] is False
    assert api.get("ai/runs").json()["runs"] == []
    client.headers.pop("Authorization")
    assert client.get("ai/status").status_code == 401


def test_proposal_requires_review(api, monkeypatch):
    from app.intelligence import gateway

    monkeypatch.setenv("AI_MODEL", "test-model")
    monkeypatch.setenv("AI_API_KEY", "not-a-real-key")

    def fake(*args, **kwargs):
        yield json.dumps(
            {
                "name": "卧推",
                "setDetails": [
                    {"weight": 60, "reps": 10},
                    {"weight": 60, "reps": 9},
                    {"weight": 60, "reps": 8, "rpe": 9},
                ],
            }
        )

    monkeypatch.setattr(gateway, "generate", fake)
    r = api.post(
        "ai/parse",
        json={
            "kind": "workout",
            "text": "今天卧推60公斤做3组，分别10、9、8次，最后一组RPE 9",
        },
    )
    assert r.status_code == 200, r.text
    p = r.json()
    assert api.post("sync", json={}).json()["changes"] == []
    assert not api.post(
        "ai/confirm", json={"id": str(uuid4()), "accept": True}
    ).is_success
    for _ in range(2):
        assert api.post("ai/confirm", json={"id": p["id"], "accept": True}).is_success
    rows = api.post("sync", json={}).json()["changes"]
    assert len(rows) == 1 and rows[0]["data"]["setDetails"][-1]["rpe"] == 9
    assert (
        api.post("ai/confirm", json={"id": p["id"], "accept": False}).status_code == 409
    )
    assert "not-a-real-key" not in api.get("export").text


def test_no_hallucinated_action(api, monkeypatch):
    from app.intelligence import gateway

    monkeypatch.setenv("AI_MODEL", "test-model")
    monkeypatch.setenv("AI_API_KEY", "fake")
    monkeypatch.setattr(
        gateway,
        "generate",
        lambda *a, **k: iter(['{"name":"X","setDetails":[{"reps":-4,"weight":90}]}']),
    )
    assert api.post("ai/parse", json=question(kind="workout")).status_code == 422
    assert api.post("sync", json={}).json()["changes"] == []


def test_knowledge_and_chat(api, monkeypatch):
    from app.intelligence import gateway

    doc = api.post(
        "ai/knowledge",
        json={"title": "我的笔记", "content": "卧推训练要点", "source": "notes"},
    ).json()
    assert doc["chunks"] == 1
    monkeypatch.setenv("AI_MODEL", "test-model")
    monkeypatch.setenv("AI_API_KEY", "fake")

    def fake(prompt, *a, **kw):
        assert "卧推训练要点" in prompt
        yield "测试"
        yield "回答"

    monkeypatch.setattr(gateway, "generate", fake)
    r = api.post("ai/chat", json={"text": "请参考我的笔记，介绍卧推握距"})
    events = [
        json.loads(line[6:])
        for line in r.text.splitlines()
        if line.startswith("data: ")
    ]
    assert events[-1]["result"]["answer"] == "测试回答"
    assert events[-1]["result"]["references"][0]["title"] == "我的笔记"
    assert api.get("ai/runs").json()["runs"][0]["status"] == "ok"


def test_weekly_once(engine, api, monkeypatch):
    from datetime import datetime

    from app.intelligence import gateway
    from app.intelligence.worker import tick

    monkeypatch.setattr(gateway, "generate", lambda *a, **k: iter(["本周回顾"]))
    now = datetime.fromisoformat("2026-12-13T20:05:00+08:00")
    assert tick(engine, now)
    assert not tick(engine, now)
    assert len(api.get("ai/history").json()["history"]) == 1


def test_daily_pulse_sync(api):
    body = {
        "op_id": str(uuid4()),
        "id": str(uuid4()),
        "base_version": 0,
        "kind": "health",
        "data": {
            "name": "心率",
            "measure": "心率",
            "date": "2026-12-09",
            "timezone": "Asia/Shanghai",
            "amount": 75,
        },
    }
    assert api.post("sync", json={"mutations": [body]}).status_code == 200
    body["data"]["amount"] = 0
    assert api.post("sync", json={"mutations": [body]}).status_code == 422
