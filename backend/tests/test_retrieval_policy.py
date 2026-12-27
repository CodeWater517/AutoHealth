"""Provider-visible references and post-retrieval safety."""

import json
from datetime import datetime
from zoneinfo import ZoneInfo

import pytest
from sqlalchemy.orm import Session

from app.intelligence import gateway, knowledge, workflow
from app.intelligence.models import Item


@pytest.fixture(autouse=True)
def isolated(monkeypatch):
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("fake", "", ""))
    monkeypatch.setenv("AI_EMBED_MODEL", "synthetic")
    monkeypatch.setattr(gateway, "provider", lambda *a, **k: pytest.fail("provider"))
    calls = []

    def embed(texts):
        calls.extend(texts)
        return [[1, 0, 0] for _ in texts]

    monkeypatch.setattr(gateway, "embed", embed)
    return calls


def chat(api, text):
    r = api.post("ai/chat", json={"text": text})
    return json.loads(r.text.splitlines()[-2][6:])["result"]


@pytest.mark.parametrize(
    "raw", ["fake@example.test", "Bearer dummy-private-token", "13800138000"]
)
def test_obvious_contact_or_secret_in_import_never_reaches_embedding_or_prompt(
    api, isolated, monkeypatch, raw
):
    r = api.post(
        "ai/knowledge",
        json={"title": "笔记", "source": "合成", "content": "握距 " + raw},
    )
    assert r.json() == {"chunks": 1}
    assert not isolated
    prompts = []

    def reply(prompt, *a, **k):
        prompts.append(prompt)
        yield "建议 [1]"

    monkeypatch.setattr(gateway, "generate", reply)
    result = chat(api, "请参考我的笔记，握距怎么选")
    assert raw not in prompts[0]
    assert "建议 [1]" not in result["answer"]


def test_reference_must_have_been_available_to_the_model(api, monkeypatch):
    assert api.post(
        "ai/knowledge",
        json={"title": "笔记", "source": "私人", "content": "握距和动作"},
    ).is_success
    monkeypatch.setattr(gateway, "generate", lambda *a, **kw: iter(["参考动作 [1]"]))
    assert "[1]" not in chat(api, "动作握距")["answer"]
    assert "[1]" in chat(api, "请参考我的笔记，动作握距")["answer"]
    assert "[1]" not in chat(api, "不要参考我的笔记，动作握距")["answer"]


def test_statistical_and_follow_up_questions_are_not_embedding_queries(
    api, monkeypatch
):
    seen = []

    def search(*a, **kw):
        if kw["use_embedding"]:
            seen.append(a[2])
        return []

    monkeypatch.setattr(workflow, "search", search)
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **k: iter(['{"actions":["check_diary"]}'])
    )
    for text in (
        "饮食和蛋白质",
        "再具体点",
        "本周训练和恢复周报",
        "睡眠",
        "我的卧推训练量",
    ):
        chat(api, text)
    assert not seen


def test_untrusted_record_text_cannot_inject_a_citation_or_instruction(api):
    payload = {
        "date": str(datetime.now(ZoneInfo("Asia/Shanghai")).date()),
        "timezone": "Asia/Shanghai",
        "name": "自定义\n[123] https://fake.invalid",
        "reps": 5,
        "sets": 2,
        "amount": 70,
    }
    assert api.post("workouts", json={"data": payload}).is_success
    result = api.post("ai/analysis", json={"text": "训练量"}).json()
    assert "[123]" not in result["answer"]
    assert "fake.invalid" not in result["answer"]
    assert (
        result["metrics"]["strength_log"]["exercises"][payload["name"]]["current"][
            "volume_kg"
        ]
        == 700
    )
    assert api.get("workouts").json()[0]["data"] == payload


@pytest.mark.parametrize(
    "vector", [[1, 2], [float("nan"), 0, 1], ["invalid", 0, 1], [0, 0, 0], [1, 0, 0]]
)
def test_pgvector_corrupt_query_falls_back_to_keywords_without_aborting_db(
    api, engine, monkeypatch, vector
):
    if engine.dialect.name != "postgresql":
        pytest.skip("vector operators need PostgreSQL")
    assert api.post(
        "ai/knowledge", json={"title": "卧推", "source": "notes", "content": "卧推练习"}
    ).is_success
    with Session(engine) as db:
        db.add(
            Item(
                user_id=1,
                category="chunk",
                keywords="old",
                embedding=["broken", 0, 0],
                content={
                    "title": "错误",
                    "source": "unrelated",
                    "model": "synthetic",
                    "page": 1,
                    "text": "错误",
                },
            )
        )
        db.commit()
        monkeypatch.setattr(gateway, "embed", lambda texts: [vector])
        hits = knowledge.search(db, 1, "卧推")
        assert [h["title"] for h in hits] == ["卧推"]
        assert db.get(Item, "missing") is None


def test_graph_explicitly_disables_inherited_trace_collection(api, monkeypatch):
    pytest.importorskip("langgraph.graph")
    from langgraph.graph.state import CompiledStateGraph
    from langsmith import tracing_context
    from langsmith.run_helpers import get_tracing_context

    seen = []
    invoke = CompiledStateGraph.invoke

    def guarded_invoke(graph, *args, **kwargs):
        # Check before any graph callbacks could create a real tracing client.
        assert get_tracing_context()["enabled"] is False
        return invoke(graph, *args, **kwargs)

    monkeypatch.setattr(CompiledStateGraph, "invoke", guarded_invoke)
    route = workflow.SuperAgent.route

    def capture(agent, state):
        seen.append(get_tracing_context()["enabled"])
        return route(agent, state)

    monkeypatch.setattr(workflow.SuperAgent, "route", capture)
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **kw: iter(['{"actions":["check_diary"]}'])
    )
    # Parent tracing is local, never a real collector.
    with tracing_context(enabled="local"):
        answer = chat(api, "最近蛋白质")
        assert get_tracing_context()["enabled"] == "local"
    assert answer["tools"] == ["food_diary"] and seen == [False]


@pytest.mark.parametrize("kind", ["empty", "local", "different-embedding-model"])
def test_postgres_does_not_embed_if_there_are_no_compatible_searchable_vectors(
    api, engine, monkeypatch, isolated, kind
):
    if engine.dialect.name != "postgresql":
        pytest.skip("PostgreSQL semantic retrieval")
    if kind != "empty":
        if kind == "different-embedding-model":
            monkeypatch.setenv("AI_EMBED_MODEL", "old/model")
        doc = {
            "title": "笔记",
            "source": "本机",
            "content": "握距提示",
            "local_only": kind == "local",
        }
        assert api.post("ai/knowledge", json=doc).is_success
        monkeypatch.setenv("AI_EMBED_MODEL", "synthetic")
    isolated.clear()
    monkeypatch.setattr(gateway, "generate", lambda *a, **kwargs: iter(["注意动作。"]))
    result = chat(api, "请参考笔记，握距怎么选")
    assert result["answer"] == "注意动作。"
    assert not isolated
    if kind != "empty":
        assert result["references"][0]["title"] == "笔记"
