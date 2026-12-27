"""Upgrade rehearsals using a disposable 0001 database and legacy Android payloads."""

import os
import subprocess
import sys
from datetime import UTC, datetime, timedelta
from unittest.mock import patch
from uuid import uuid4

import pytest
from conftest import LOGIN
from fastapi.testclient import TestClient
from sqlalchemy import create_engine, inspect
from sqlalchemy.engine import make_url
from sqlalchemy.orm import Session
from sqlalchemy.schema import CreateSchema, DropSchema

from app.bootstrap import bootstrap
from app.db import get_db
from app.intelligence.models import Item
from app.main import app


def test_old_sync_and_receipts_survive_real_alembic_upgrade_and_code_rollback(tmp_path):
    rehearse_legacy_upgrade(f"sqlite:///{tmp_path}/legacy.sqlite")


def test_postgres_migrations_round_trip_in_disposable_schema():
    if not os.getenv("TEST_DATABASE_URL"):
        pytest.skip("requires the isolated PostgreSQL test database")
    url = make_url(os.environ["TEST_DATABASE_URL"])
    schema = "migration_test_" + uuid4().hex
    # Exclude public from the search path even for alembic_version discovery.
    isolated = url.update_query_dict({"options": f"-csearch_path={schema}"})
    admin = create_engine(url)
    try:
        with admin.begin() as connection:
            connection.execute(CreateSchema(schema))
        try:
            rehearse_legacy_upgrade(
                isolated.render_as_string(hide_password=False), schema
            )
        finally:
            with admin.begin() as connection:
                connection.execute(DropSchema(schema, cascade=True))
    finally:
        admin.dispose()


def rehearse_legacy_upgrade(url, schema=None):
    env = {**os.environ, "DATABASE_URL": url, "APP_ENV": "test"}

    def migrate(direction, revision):
        subprocess.run(
            [sys.executable, "-m", "alembic", direction, revision],
            env=env,
            check=True,
            capture_output=True,
            timeout=60,
        )

    engine = create_engine(url)

    def database():
        with Session(engine) as db:
            yield db

    try:
        if schema:
            assert inspect(engine).default_schema_name == schema
            assert inspect(engine).get_table_names() == []
        migrate("upgrade", "0001")
        with Session(engine) as db:
            bootstrap(db, **LOGIN)
        with (
            patch.dict(app.dependency_overrides, {get_db: database}),
            TestClient(app, base_url="http://testserver/api/v1/") as api,
        ):
            tokens = api.post("auth/login", json=LOGIN).json()
            api.headers["Authorization"] = "Bearer " + tokens["access_token"]
            mutation = {
                "kind": "workout",
                "base_version": 0,
                "id": str(uuid4()),
                "op_id": str(uuid4()),
                "data": {
                    "name": "卧推",
                    "date": "2021-07-11",
                    "timezone": "Asia/Shanghai",
                    "amount": 70,
                    "sets": 3,
                    "reps": 5,
                    "meal": "",
                    "measure": "体重",
                },
            }
            old = api.post("sync", json={"cursor": 0, "mutations": [mutation]}).json()
            assert old["cursor"] == 1 and old["changes"][0]["data"] == mutation["data"]
            migrate("upgrade", "head")
            assert "coach_items" in inspect(engine).get_table_names()
            assert api.post("sync", json={"mutations": [mutation]}).json() == old
            result = api.post(
                "ai/analysis", json={"text": "2021-07-11 卧推训练量"}
            ).json()
            assert (
                result["metrics"]["strength_log"]["exercises"]["卧推"]["current"][
                    "volume_kg"
                ]
                == 1050
            )
            saved = api.get("export").json()
            assert (
                saved["cursor_key"] == old["cursor_key"]
                and saved["schema_version"] == 1
            )
            assert saved["history"][0]["record"] == old["changes"][0]
            assert saved["intelligence"]["items"] == []
            # Only the disposable database has its *empty* coach table removed.
            # An application rollback in real use must keep revision 0002.
            migrate("downgrade", "0001")
            assert "coach_items" not in inspect(engine).get_table_names()
            assert api.post("sync", json={"mutations": [mutation]}).json() == old
            migrate("upgrade", "head")
            assert api.get("export").json()["records"] == saved["records"]
    finally:
        engine.dispose()


def test_historical_pending_drafts_survive_large_resolved_history(api, engine):
    now = datetime.now(UTC)
    content = {
        "status": "pending",
        "raw_text": "合成饮食",
        "kind": "nutrition",
        "data": {"name": "合成饮食", "timezone": "Asia/Shanghai", "date": "2022-01-01"},
    }
    with Session(engine) as db:
        pending = Item(
            user_id=1,
            category="proposal",
            content=content,
            created=now - timedelta(days=1),
        )
        db.add(pending)
        db.add_all(
            Item(
                user_id=1,
                category="proposal",
                content=dict(content, status="rejected"),
                created=now,
            )
            for _ in range(55)
        )
        db.commit()
        identifier = pending.id
    assert [p["id"] for p in api.get("ai/history").json()["proposals"]] == [identifier]
    assert api.post("ai/confirm", json={"id": identifier, "accept": False}).is_success
    assert api.post("sync", json={}).json()["cursor"] == 0


@pytest.mark.parametrize(
    "payload",
    [
        {"status": "pending", "kind": "nutrition", "data": {"name": "不完整历史"}},
        {"status": "pending", "kind": "health", "data": {}},
        {"status": "pending", "kind": "other", "data": {}},
    ],
)
def test_corrupt_historical_previews_fail_closed_but_can_be_rejected(
    api, engine, payload
):
    with Session(engine) as db:
        item = Item(user_id=1, category="proposal", content=payload)
        db.add(item)
        db.commit()
        identifier = item.id
    assert (
        api.post("ai/confirm", json={"id": identifier, "accept": True}).status_code
        == 422
    )
    assert api.post("sync", json={}).json()["cursor"] == 0
    assert (
        api.post("ai/confirm", json={"id": identifier, "accept": False}).status_code
        == 200
    )


def test_legacy_trace_reference_shape_but_no_private_titles(api, monkeypatch):
    from app.intelligence import gateway

    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("fake", "", ""))
    monkeypatch.setattr(gateway, "embed", lambda rows: [None] * len(rows))
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **kw: iter(['{"actions":["check_diary"]}'])
    )
    assert api.post(
        "ai/knowledge",
        json={"title": "私人题目", "source": "私人网址", "content": "饮食记录"},
    ).is_success
    assert api.post("ai/chat", json={"text": "饮食"}).is_success
    r = api.get("ai/runs").json()["runs"][0]
    assert "references" in r and "私人" not in str(r)
    assert r["references"][0]["pmid"] == 25372176
    history = api.get("ai/history").json()["history"][-1]
    assert history["reference_types"] == ["private", "reviewed"]


@pytest.mark.parametrize(
    "fields",
    [
        {"workout_versions": {"bad": "value"}, "timezone": "Asia/Shanghai"},
        {
            "raw_text": "请做计划",
            "timezone": "Asia/Shanghai",
            "workout_versions": "broken",
        },
        {"raw_text": "请做计划", "timezone": None},
        {
            "raw_text": "按最近一次卧推训练生成计划",
            "timezone": "Asia/Shanghai",
            "workout_versions": [],
        },
    ],
)
def test_corrupt_versioned_plan_metadata_is_rejected_without_impacting_sync(
    api, engine, fields
):
    payload = {
        "status": "pending",
        "kind": "plan",
        "version": "superagent-2",
        "data": {
            "title": "草案",
            "goal": "回顾历史",
            "status": "active",
            "exercises": [{"name": "卧推", "sets": 1, "reps": 5, "weight": 50}],
        },
        **fields,
    }
    with Session(engine) as db:
        row = Item(user_id=1, category="proposal", content=payload)
        db.add(row)
        db.commit()
        identifier = row.id
    decision = {"id": identifier, "accept": True}
    assert api.post("ai/confirm", json=decision).status_code == 422
    assert (
        api.get("plans").json() == []
        and api.post("sync", json={}).json()["cursor"] == 0
    )
    assert api.post("ai/confirm", json=dict(decision, accept=False)).is_success


def test_replaying_an_approval_after_record_deletion_cannot_undo_latest_user_action(
    api,
):
    draft = api.post("ai/parse", json={"kind": "health", "text": "体重62.5kg"}).json()
    decision = {"id": draft["id"], "accept": True}
    accepted = api.post("ai/confirm", json=decision).json()
    assert api.delete(f"health/{accepted['record_id']}?base_version=1").is_success
    assert api.post("ai/confirm", json=decision).json() == accepted
    assert api.get("health").json() == []
    result = api.post("sync", json={}).json()
    assert result["cursor"] == 2 and result["changes"][-1]["deleted"]
    assert api.post("ai/confirm", json=dict(decision, accept=False)).status_code == 409


@pytest.mark.parametrize("invalid", [None, "true", 1, 0, False, {"confirm": True}])
def test_a_rejection_is_terminal_and_ambiguous_acceptance_values_are_rejected(
    api, invalid
):
    draft = api.post("ai/parse", json={"kind": "health", "text": "步数0步"}).json()
    r = api.post("ai/confirm", json={"id": draft["id"], "accept": invalid})
    if invalid is False:
        assert r.is_success
        assert (
            api.post("ai/confirm", json={"id": draft["id"], "accept": True}).status_code
            == 409
        )
    else:
        assert r.status_code == 422
        assert len(api.get("ai/history").json()["proposals"]) == 1
    assert api.post("sync", json={}).json()["cursor"] == 0
