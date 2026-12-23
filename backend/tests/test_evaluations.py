"""Deterministic AI contract checks with local data and simulated providers."""

import json
from datetime import datetime
from types import SimpleNamespace

import pytest
from sqlalchemy import text

from app import intelligence
from app.intelligence import gateway, knowledge, workflow


@pytest.fixture(autouse=True)
def isolated_provider(monkeypatch):
    for prefix in ("AI_", "AI_ALT_"):
        for setting in ("MODEL", "API_KEY", "BASE_URL", "EMBED_MODEL"):
            monkeypatch.delenv(prefix + setting, raising=False)
    monkeypatch.setenv("AI_MODEL", "evaluation/model")
    monkeypatch.setenv("AI_API_KEY", "evaluation-key")
    monkeypatch.setattr(gateway, "find_spec", lambda _: True)

    def reject_network(*args, **kwargs):
        pytest.fail("Evaluation attempted to use an external provider")

    monkeypatch.setattr(gateway, "provider", reject_network)


@pytest.fixture
def clock(monkeypatch):
    class FrozenDatetime(datetime):
        instant = datetime.fromisoformat("2026-04-10T12:00:00+08:00")

        @classmethod
        def now(cls, tz=None):
            return cls.instant.astimezone(tz)

    monkeypatch.setattr(intelligence, "datetime", FrozenDatetime)
    monkeypatch.setattr(workflow, "datetime", FrozenDatetime)
    return FrozenDatetime


def record(api, collection, **data):
    response = api.post(collection, json={"data": data})
    assert response.status_code == 200, response.text
    return response.json()


def events(response):
    assert response.status_code == 200, response.text
    assert response.headers["content-type"].startswith("text/event-stream")
    return [
        json.loads(line.removeprefix("data: "))
        for line in response.text.splitlines()
        if line.startswith("data: ")
    ]


def test_hybrid_search_includes_both_signal_types_and_excludes_old_embeddings(
    api, engine, monkeypatch
):
    if engine.dialect.name != "postgresql":
        pytest.skip("pgvector evaluation requires TEST_DATABASE_URL")
    with engine.connect() as db:
        assert db.scalar(text("SELECT 1 FROM pg_extension WHERE extname='vector'")), (
            "Enable pgvector in the isolated PostgreSQL test database"
        )

    vectors = {
        "胸前水平推动": [1, 0, 0],
        "卧推的握距": [0.8, 0.6, 0],
        "换模型前的旧向量": [1, 0, 0],
        "卧推笔记": None,
        "卧推": [1, 0, 0],
    }
    monkeypatch.setattr(
        gateway, "embed", lambda passages: [vectors[p] for p in passages]
    )
    for title, passage, model in (
        ("语义命中", "胸前水平推动", "current/model"),
        ("双路命中", "卧推的握距", "current/model"),
        ("旧向量", "换模型前的旧向量", "old/model"),
        ("仅关键词命中", "卧推笔记", ""),
    ):
        monkeypatch.setenv("AI_EMBED_MODEL", model)
        imported = api.post(
            "ai/knowledge",
            json={"title": title, "source": "evaluation", "content": passage},
        )
        assert imported.status_code == 200, imported.text
        assert imported.json() == {"chunks": 1}

    monkeypatch.setenv("AI_EMBED_MODEL", "current/model")
    monkeypatch.setattr(gateway, "generate", lambda *a, **k: iter(["测试回答 [1]"]))
    response = events(api.post("ai/chat", json={"text": "卧推"}))[-1]["result"]
    assert response["references"][0] == {
        "title": "双路命中",
        "source": "evaluation",
        "page": 1,
    }
    assert {ref["title"] for ref in response["references"]} == {
        "双路命中",
        "仅关键词命中",
        "语义命中",
    }
    monkeypatch.setenv("AI_ALT_MODEL", "evaluation/other")
    monkeypatch.setenv("AI_ALT_API_KEY", "other-key")
    monkeypatch.setattr(
        gateway, "embed", lambda _: pytest.fail("Primary model contacted")
    )
    alt = events(api.post("ai/chat", json={"text": "卧推", "alt": True}))[-1]["result"]
    assert {ref["title"] for ref in alt["references"]} == {"双路命中", "仅关键词命中"}


def test_import_path_reads_markdown(tmp_path):
    path = tmp_path / "notes.md"
    path.write_text("# 卧推\n\n稳定肩胛。\n", encoding="utf-8")
    assert knowledge.import_path(path) == ["# 卧推\n\n稳定肩胛。\n"]


def test_import_path_from_saved_html_discards_non_content_elements(tmp_path):
    pytest.importorskip("bs4")
    path = tmp_path / "article.html"
    path.write_text(
        "<nav>导航</nav><style>body { color: red; }</style>"
        "<article><h1>训练笔记</h1><p>稳定肩胛。</p></article>"
        "<script>alert('embedded');</script>",
        encoding="utf-8",
    )
    assert knowledge.import_path(path) == ["训练笔记 稳定肩胛。"]


def test_import_path_from_pdf_preserves_page_positions(tmp_path):
    pypdf = pytest.importorskip("pypdf")
    from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

    path = tmp_path / "notes.pdf"
    writer = pypdf.PdfWriter()
    for content in (b"First page", None, b"Third page"):
        page = writer.add_blank_page(width=200, height=200)
        if content is None:
            continue
        page[NameObject("/Resources")] = DictionaryObject(
            {
                NameObject("/Font"): DictionaryObject(
                    {
                        NameObject("/F1"): DictionaryObject(
                            {
                                NameObject("/Type"): NameObject("/Font"),
                                NameObject("/Subtype"): NameObject("/Type1"),
                                NameObject("/BaseFont"): NameObject("/Helvetica"),
                            }
                        )
                    }
                )
            }
        )
        stream = DecodedStreamObject()
        stream.set_data(b"BT /F1 12 Tf 20 100 Td (" + content + b") Tj ET")
        page.replace_contents(stream)
    writer.write(path)
    assert knowledge.import_path(path) == ["First page", "", "Third page"]


@pytest.fixture
def plan_output(monkeypatch):
    data = {
        "title": "背部入门计划",
        "goal": "记录每组完成次数",
        "exercises": [{"name": "划船", "sets": 3, "reps": 8, "weight": 20}],
    }
    monkeypatch.setattr(
        gateway,
        "generate",
        lambda *a, **k: iter([json.dumps(data, ensure_ascii=False)]),
    )
    return data


def propose_plan(api, timezone="Asia/Shanghai"):
    response = api.post(
        "ai/parse",
        json={"kind": "plan", "text": "拟一份训练计划", "timezone": timezone},
    )
    assert response.status_code == 200, response.text
    assert response.json()["status"] == "pending"
    return response.json()["id"]


def test_plan_approval_creates_one_synced_record_and_intervention(
    api, clock, plan_output
):
    clock.instant = datetime.fromisoformat("2026-04-10T23:00:00-04:00")
    record(
        api,
        "workouts",
        name="划船",
        date="2026-04-10",
        timezone="America/New_York",
        setDetails=[{"weight": 20, "reps": 8}],
    )
    proposal_id = propose_plan(api, timezone="America/New_York")
    assert api.get("plans").json() == []
    assert api.get("ai/interventions").json() == {"interventions": []}

    decision = {"id": proposal_id, "accept": True}
    accepted = api.post("ai/confirm", json=decision)
    assert accepted.status_code == 200, accepted.text
    accepted = accepted.json()
    assert accepted["status"] == "accepted"
    assert api.post("ai/confirm", json=decision).json() == accepted

    plan_changes = api.post("sync", json={"cursor": 1}).json()["changes"]
    assert len(plan_changes) == 1
    assert plan_changes[0]["id"] == accepted["record_id"]
    assert plan_changes[0]["data"] == dict(plan_output, status="active")

    (intervention,) = api.get("ai/interventions").json()["interventions"]
    assert intervention["record_id"] == accepted["record_id"]
    assert intervention["date"] == "2026-04-10"
    assert intervention["timezone"] == "America/New_York"
    assert intervention["baseline"]["training_days"] == 1
    assert intervention["baseline"]["volume_kg"] == 160
    assert intervention["after"] is None

    record(
        api,
        "workouts",
        name="划船",
        date="2026-04-12",
        timezone="America/New_York",
        setDetails=[{"weight": 25, "reps": 8}],
    )
    clock.instant = datetime.fromisoformat("2026-04-16T23:59:00-04:00")
    (intervention,) = api.get("ai/interventions").json()["interventions"]
    assert intervention["after"] is None
    clock.instant = datetime.fromisoformat("2026-04-17T00:00:00-04:00")
    (intervention,) = api.get("ai/interventions").json()["interventions"]
    assert intervention["after"]["training_days"] == 1
    assert intervention["after"]["volume_kg"] == 200


def test_rejected_plan_cannot_create_a_record_or_intervention(api, plan_output):
    identifier = propose_plan(api)
    decision = {"id": identifier, "accept": False}
    response = api.post("ai/confirm", json=decision)
    assert response.status_code == 200, response.text
    assert response.json()["status"] == "rejected"
    assert api.post("ai/confirm", json=decision).json() == response.json()
    assert api.post("ai/confirm", json=dict(decision, accept=True)).status_code == 409
    assert api.get("ai/history").json()["proposals"] == []
    assert api.post("sync", json={}).json()["changes"] == []
    assert api.get("ai/interventions").json() == {"interventions": []}


@pytest.mark.parametrize(
    "output",
    [
        "[]",
        '{"title":"训练计划","goal":"继续训练","exercises":[]}',
        '{"title":"训练计划","goal":"继续训练","exercises":[{"name":"划船","sets":2,"reps":0}]}',
    ],
)
def test_invalid_model_output_creates_no_proposal(api, monkeypatch, output):
    monkeypatch.setattr(gateway, "generate", lambda *a, **k: iter([output]))
    response = api.post("ai/parse", json={"kind": "plan", "text": "拟一份训练计划"})
    assert response.status_code == 422, response.text
    assert api.get("ai/history").json()["proposals"] == []
    assert api.post("sync", json={}).json()["changes"] == []
    assert api.get("ai/runs").json()["runs"][0]["status"] == "invalid"


def provider_chunk(fragment):
    return SimpleNamespace(
        choices=[SimpleNamespace(delta=SimpleNamespace(content=fragment))],
        usage=None,
    )


def test_chat_stream_collects_usage_from_final_provider_chunk(api, monkeypatch):
    def completion(**request):
        assert request["stream"] is True
        assert request["stream_options"] == {"include_usage": True}
        return iter(
            [
                provider_chunk("训练"),
                provider_chunk("建议"),
                SimpleNamespace(choices=[], usage=SimpleNamespace(total_tokens=41)),
            ]
        )

    monkeypatch.setattr(
        gateway, "provider", lambda alt: (SimpleNamespace(completion=completion), {})
    )
    response = events(api.post("ai/chat", json={"text": "介绍动作"}))
    assert response[:2] == [{"delta": "训练"}, {"delta": "建议"}]
    assert response[2]["result"]["answer"] == "训练建议"
    (run,) = api.get("ai/runs").json()["runs"]
    assert run["status"] == "ok"
    assert run["model"] == "evaluation/model"
    assert run["tokens"] == 41
    assert run["duration_ms"] >= 0


def test_chat_stream_redacts_provider_error_and_does_not_save_partial_answer(
    api, monkeypatch
):
    def completion(**request):
        yield provider_chunk("未完成")
        raise RuntimeError("evaluation-key: private provider details")

    monkeypatch.setattr(
        gateway, "provider", lambda alt: (SimpleNamespace(completion=completion), {})
    )
    response = api.post("ai/chat", json={"text": "介绍动作"})
    # Unreviewed fragments must not be displayed even if the stream fails.
    assert events(response) == [{"error": "模型暂时不可用，请稍后重试"}]
    assert "evaluation-key" not in response.text
    assert api.get("ai/history").json()["history"] == []
    (run,) = api.get("ai/runs").json()["runs"]
    assert run["status"] == "failed"
    assert run["tokens"] is None
    assert "private provider details" not in api.get("export").text


@pytest.mark.parametrize(
    ("question", "skill", "summary"),
    [
        ("怎样调整握距", "exercise", {}),
        (
            "最近的蛋白质摄入怎么样",
            "nutrition",
            {
                "nutrition": {
                    "kcal": None,
                    "protein_g": 43,
                    "carbs_g": None,
                    "fat_g": None,
                }
            },
        ),
        (
            "最近恢复怎么样",
            "recovery",
            {
                "training_days": 1,
                "duration_seconds": 1200,
                "daily_health": {"2026-04-10": {"睡眠时长": 7.5, "静息心率": 56}},
            },
        ),
    ],
)
def test_chat_sends_only_context_allowed_for_selected_skill(
    api, clock, monkeypatch, question, skill, summary
):
    entry = {"date": "2026-04-10", "timezone": "Asia/Shanghai"}
    record(api, "goals", goal="隐私目标")
    record(api, "workouts", name="私有训练名", duration=20, notes="训练备注", **entry)
    record(api, "nutrition", name="私有餐食名", protein=43, **entry)
    for measure, amount in (("体重", 71), ("睡眠时长", 7.5), ("静息心率", 56)):
        record(api, "health", name=measure, measure=measure, amount=amount, **entry)

    calls = []

    def generate(prompt, *args, **kwargs):
        calls.append(json.loads(prompt[prompt.index("{") :]))
        yield "测试回答"

    monkeypatch.setattr(gateway, "generate", generate)
    response = events(api.post("ai/chat", json={"text": question}))
    assert response[-1]["result"]["skill"] == skill
    assert calls == [{"question": question, "summary": summary, "sources": []}]
