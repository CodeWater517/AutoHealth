"""Deliberately narrow offline input, with the same review protocol as AI drafts."""

import json
from datetime import date, datetime
from zoneinfo import ZoneInfo

import pytest
from sqlalchemy import select
from sqlalchemy.orm import Session

from app import intelligence
from app.intelligence import gateway, workflow
from app.intelligence.models import Item
from app.intelligence.skills import private_input


@pytest.fixture(autouse=True)
def local(monkeypatch):
    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            return cls(2026, 4, 10, 1, tzinfo=ZoneInfo("Asia/Shanghai")).astimezone(tz)

    def deny(*a, **kw):
        pytest.fail("unexpected remote operation")

    monkeypatch.setattr(intelligence, "datetime", Clock)
    monkeypatch.setattr(workflow, "datetime", Clock)
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("synthetic", "", ""))
    monkeypatch.setenv("AI_EMBED_MODEL", "synthetic")
    for name in ("provider", "generate", "embed"):
        monkeypatch.setattr(gateway, name, deny)


def stage(api, kind, text, **kw):
    return api.post(
        "ai/parse", json={"kind": kind, "text": text, "local_only": True, **kw}
    )


@pytest.mark.parametrize(
    ("kind", "text", "fields", "day"),
    [
        (
            "workout",
            "昨天卧推60kg 3×8",
            {"name": "卧推", "amount": 60, "sets": 3, "reps": 8},
            9,
        ),
        (
            "workout",
            "前天深蹲 50公斤 三组 每组八次",
            {"name": "深蹲", "amount": 50, "sets": 3, "reps": 8},
            8,
        ),
        ("workout", "俯卧撑3组10次", {"name": "俯卧撑", "sets": 3, "reps": 10}, 10),
        (
            "workout",
            "2026-04-01 引体向上0千克2组8次",
            {"name": "引体向上", "amount": 0, "sets": 2, "reps": 8},
            1,
        ),
        (
            "workout",
            "跑步30分钟5公里",
            {"name": "跑步", "duration": 30, "distance": 5},
            10,
        ),
        ("workout", "记录昨晚骑行 20 min", {"name": "骑行", "duration": 20}, 9),
        (
            "nutrition",
            "早餐豆浆，80千卡，蛋白质5克，脂肪0克",
            {"name": "豆浆", "meal": "早餐", "amount": 80, "protein": 5, "fat": 0},
            10,
        ),
        (
            "nutrition",
            "昨天午餐米饭 200kcal 碳水40g",
            {"name": "米饭", "meal": "午餐", "amount": 200, "carbs": 40},
            9,
        ),
        (
            "nutrition",
            "晚餐鸡蛋，蛋白质 6.5 g",
            {"name": "鸡蛋", "meal": "晚餐", "protein": 6.5},
            10,
        ),
        (
            "nutrition",
            "加餐酸奶 热量 100 千卡 蛋白质5克脂肪2克碳水8克",
            {
                "name": "酸奶",
                "meal": "加餐",
                "amount": 100,
                "protein": 5,
                "fat": 2,
                "carbs": 8,
            },
            10,
        ),
    ],
)
def test_offline_previews_never_fall_back_and_confirm_exactly_once(
    api, kind, text, fields, day
):
    response = stage(api, kind, text, alt=True)
    assert response.is_success, response.text
    p = response.json()
    assert p["data"] == {
        **fields,
        "source": "本地解析",
        "date": str(date(2026, 4, day)),
        "timezone": "Asia/Shanghai",
    }
    assert p["status"] == "pending"
    assert api.get("ai/runs").json()["runs"][0]["model"] == "local"
    assert api.post("sync", json={}).json()["cursor"] == 0
    for _ in range(2):
        assert api.post("ai/confirm", json={"id": p["id"], "accept": True}).is_success
    (only,) = api.post("sync", json={}).json()["changes"]
    assert only["data"] == p["data"]


@pytest.mark.parametrize(
    ("kind", "text"),
    [
        ("plan", "给我一个全新的训练计划"),
        ("workout", "训练三组"),
        ("workout", "深蹲30kg 3×8，不确定"),
        ("workout", "卧推三组"),
        ("workout", "卧推-30kg3组8次"),
        ("workout", "卧推50斤3组8次"),
        ("workout", "今天卧推40kg三组8次明天再加重"),
        ("workout", "跑步5公里"),
        ("workout", "跑步30分钟与步行1公里"),
        ("workout", "跑步30分钟，60千卡"),
        ("workout", "今天没有跑步30分钟"),
        ("workout", "我胸痛跑步30分钟"),
        ("nutrition", "早餐豆浆"),
        ("nutrition", "早饭喝了大概200毫升豆浆"),
        ("nutrition", "早餐豆浆100克"),
        ("nutrition", "午餐鸡肉，蛋白质5克蛋白质10克"),
        ("nutrition", "晚餐鸡肉 蛋白质 -5g"),
        ("nutrition", "早餐豆浆80千卡和米饭100千卡"),
        ("nutrition", "早餐豆浆80千卡 蛋白质5克碳水"),
        ("nutrition", "早餐200ml豆浆"),
        ("nutrition", "明天早餐豆浆80千卡"),
        ("nutrition", "早餐豆浆80千卡 fake@example.com"),
    ],
)
def test_unrecognized_local_formats_do_not_trigger_online_parsing(api, kind, text):
    assert stage(api, kind, text).status_code == 422
    assert api.get("ai/history").json()["proposals"] == []
    assert api.post("sync", json={}).json()["changes"] == []


def test_offline_parse_does_not_require_provider_or_credentials(api, monkeypatch):
    monkeypatch.setattr(gateway, "enabled", lambda *a: False)
    assert stage(api, "workout", "慢跑 30分钟").is_success
    assert stage(api, "nutrition", "午餐鸡蛋 脂肪3克").is_success
    assert stage(api, "health", "体重 65kg").is_success
    assert stage(api, "workout", "卧推 3组8次", local_only="true").status_code == 422


def test_document_stays_local_for_embedding_and_explicit_future_retrieval(
    api, engine, monkeypatch
):
    doc = {
        "title": "个人笔记",
        "source": "本机",
        "content": "握距 私人短语",
        "local_only": True,
    }
    assert api.post("ai/knowledge", json=doc).json() == {"chunks": 1}
    with Session(engine) as db:
        row = db.scalar(select(Item).filter_by(category="chunk"))
        assert row.content["local_only"] and row.embedding is None
    prompts = []

    def generate(prompt, *a, **kw):
        prompts.append(prompt)
        yield "请查阅笔记 [1]"

    monkeypatch.setattr(gateway, "generate", generate)
    # The server may embed the user's new question, never the protected note.
    queries = []

    def embed(texts):
        queries.extend(texts)
        return [None] * len(texts)

    monkeypatch.setattr(gateway, "embed", embed)
    r = api.post("ai/chat", json={"text": "请参考我的笔记，握距怎么调整"})
    result = json.loads(r.text.splitlines()[-2][6:])["result"]
    assert result["references"][0]["title"] == doc["title"]
    assert "私人短语" not in str(prompts + queries)
    assert "请查阅笔记" not in result["answer"]


@pytest.mark.parametrize(
    "raw",
    [
        "138 0013 8000",
        "１３８００１３８０００",
        "139-0000-0000",
        "fake＠example．org",
        "138\u200b00138000",
        "bearer sample-token",
    ],
)
def test_redaction_also_covers_common_visual_separators(raw):
    assert private_input(raw)


def chat(api, text, **fields):
    r = api.post("ai/chat", json={"text": text, **fields})
    assert r.is_success, r.text
    events = [
        json.loads(line[6:])
        for line in r.text.splitlines()
        if line.startswith("data: ")
    ]
    result = events[-1]["result"]
    assert "".join(event["delta"] for event in events[:-1]) == result["answer"]
    return result


def test_local_sse_with_no_provider_preserves_chat_contract_and_never_writes_records(
    api, monkeypatch
):
    monkeypatch.setattr(gateway, "enabled", lambda *a: False)
    monkeypatch.setattr(
        workflow, "search", lambda *a, **k: pytest.fail("external retrieval")
    )
    assert api.post(
        "nutrition",
        json={
            "data": {
                "date": "2026-04-10",
                "timezone": "Asia/Shanghai",
                "name": "合成午餐",
                "protein": 80,
            }
        },
    ).is_success
    first = chat(api, "今天蛋白质", local_only=True)
    assert first["tools"] == ["food_diary"] and "80 克" in first["answer"]
    assert first["local_only"]
    other = chat(api, "介绍握距技巧", local_only=True)
    assert other["tools"] == [] and other["local_only"]
    assert other["answer"].startswith("想查哪项记录？")
    weekly = chat(api, "本周周报", mode="weekly", local_only=True)
    assert weekly["mode"] == "weekly" and weekly["local_only"]
    assert all(
        run["model"] == "local" and run["tokens"] == 0
        for run in api.get("ai/runs").json()["runs"]
    )
    assert len(api.get("ai/history").json()["history"]) == 3
    assert api.post("sync", json={}).json()["cursor"] == 1
    assert api.post("ai/chat", json={"text": "普通问答"}).status_code == 503


@pytest.mark.parametrize(
    ("text", "flags"),
    [
        ("只在本地分析我的蛋白质", {}),
        ("不要联网，看看蛋白质", {}),
        ("请不要把我的饮食发给模型", {}),
        ("offline only: protein", {}),
        ("今天蛋白质", {"local_only": True}),
    ],
)
def test_privacy_choice_carries_through_same_topic_followups(
    api, monkeypatch, text, flags
):
    monkeypatch.setattr(workflow, "search", lambda *a, **k: pytest.fail("retrieval"))
    r = chat(api, text, **flags)
    assert r["local_only"] and r["tools"] == ["food_diary"]
    for phrase in ("继续", "今天呢"):
        r = chat(api, phrase)
        assert r["follow_up"] and r["local_only"] and r["tools"] == ["food_diary"]
    assert len(api.get("ai/history").json()["history"]) == 3


def test_explicit_local_request_has_no_model_or_document_retrieval(api, monkeypatch):
    monkeypatch.setattr(workflow, "search", lambda *a, **k: pytest.fail("retrieval"))
    result = chat(api, "请参考我的笔记讲解动作", alt=True, local_only=True)
    assert result["references"] == [] and result["local_only"]
    assert result["answer"].startswith("想查哪项记录？")
    assert (
        api.post("ai/chat", json={"text": "训练", "local_only": 1}).status_code == 422
    )
    assert (
        api.post(
            "ai/parse",
            json={"kind": "plan", "text": "请离线处理，不要联网，制定新计划"},
        ).status_code
        == 422
    )
