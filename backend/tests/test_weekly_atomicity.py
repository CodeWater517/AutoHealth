"""Crash and ownership tests for the already existing opt-in weekly report worker."""

from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta

import pytest
from sqlalchemy import select
from sqlalchemy.orm import Session

from app import intelligence
from app.intelligence import gateway, worker
from app.intelligence.models import Item

NOW = datetime.fromisoformat("2026-12-13T20:05:00+08:00")
LATER = NOW + timedelta(minutes=16)


@pytest.fixture(autouse=True)
def isolate(monkeypatch):
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("stub", "", ""))
    monkeypatch.setattr(gateway, "provider", lambda *a: pytest.fail("network"))
    monkeypatch.setattr(gateway, "embed", lambda c: [None] * len(c))
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **kw: iter(['{"actions":["check_load"]}'])
    )


def job(engine):
    with Session(engine) as db:
        return db.scalars(select(Item.content).filter_by(category="weekly")).one()


def test_committed_chat_survives_worker_loss_without_a_second_publication(
    engine, api, monkeypatch
):
    original = worker.chat_events

    def disconnect(*a, **kw):
        for event in original(*a, **kw):
            if "result" in event:
                raise RuntimeError("lost worker after commit")
            yield event

    monkeypatch.setattr(worker, "chat_events", disconnect)
    with pytest.raises(RuntimeError):
        worker.tick(engine, NOW)
    assert len(api.get("ai/history").json()["history"]) == 1
    assert job(engine).get("done")
    monkeypatch.setattr(worker, "chat_events", original)
    assert not worker.tick(engine, LATER)
    assert len(api.get("ai/history").json()["history"]) == 1


def test_stale_worker_cannot_commit_after_a_new_lease_wins(engine, api, monkeypatch):
    calls = []

    def slow_model(*a, **kw):
        calls.append(True)
        if len(calls) == 1:
            assert worker.tick(engine, LATER)
        yield '{"actions":["check_sleep"]}'

    monkeypatch.setattr(gateway, "generate", slow_model)
    assert not worker.tick(engine, NOW)
    assert len(calls) == 2
    assert job(engine)["attempt"] == 2 and job(engine)["done"]
    assert len(api.get("ai/history").json()["history"]) == 1
    assert api.post("sync", json={}).json()["cursor"] == 0


def test_failure_before_conversation_commit_rolls_back_job_and_can_retry(
    engine, api, monkeypatch
):
    original = intelligence.save

    def fail_history(db, uid, category, content, **kw):
        if category == "chat":
            raise ValueError("write failed")
        return original(db, uid, category, content, **kw)

    monkeypatch.setattr(intelligence, "save", fail_history)
    assert not worker.tick(engine, NOW)
    assert not job(engine).get("done") and not api.get("ai/history").json()["history"]
    assert not worker.tick(engine, NOW + timedelta(minutes=14))
    monkeypatch.setattr(intelligence, "save", original)
    assert worker.tick(engine, LATER)
    assert job(engine)["done"] and job(engine)["attempt"] == 2
    assert len(api.get("ai/history").json()["history"]) == 1


def test_job_claim_is_serialized_across_parallel_runners(engine, api):
    with ThreadPoolExecutor(max_workers=3) as pool:
        won = list(pool.map(lambda _: worker.tick(engine, NOW), range(3)))
    assert sorted(won) == [False, False, True]
    assert job(engine)["done"] and len(api.get("ai/history").json()["history"]) == 1
