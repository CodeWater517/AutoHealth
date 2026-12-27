"""A disposable owner and provider simulator. No command accepts an external URL."""

import json
import socket
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from datetime import UTC, date, datetime
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from uuid import NAMESPACE_OID, uuid5
from zoneinfo import ZoneInfo

from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import Session

from app import intelligence
from app.bootstrap import bootstrap
from app.db import Base, get_db
from app.intelligence import gateway, workflow
from app.main import app

ZONE = "Asia/Shanghai"


def key(label):
    return str(uuid5(NAMESPACE_OID, "autohealth/synthetic/" + label))


def mutation(label, kind, payload, version=0, deleted=False):
    return {
        "op_id": key(f"op/{label}/{version}/{deleted}"),
        "id": key(label),
        "base_version": version,
        "kind": kind,
        "data": payload,
        "deleted": deleted,
    }


@dataclass
class Lab:
    api: TestClient
    engine: object
    today: date
    prompts: list[str] = field(default_factory=list)
    embeddings: list[str] = field(default_factory=list)
    answer: str = '{"actions":["check_diary"]}'

    def generate(self, prompt, *args, **kwargs):
        self.prompts.append(prompt)
        half = len(self.answer) // 2
        yield self.answer[:half]
        yield self.answer[half:]

    def embed(self, chunks):
        self.embeddings.extend(chunks)
        return [None] * len(chunks)

    def chat(self, text, mode="chat"):
        r = self.api.post("ai/chat", json={"text": text, "mode": mode})
        r.raise_for_status()
        chunks = [
            json.loads(line[6:])
            for line in r.text.splitlines()
            if line.startswith("data: ")
        ]
        answer = chunks[-1]["result"]
        if "".join(c["delta"] for c in chunks[:-1]) != answer["answer"]:
            raise ValueError("SSE mismatch")
        return answer

    def analysis(self, text):
        r = self.api.post("ai/analysis", json={"text": text})
        r.raise_for_status()
        return r.json()


@contextmanager
def sandbox(api, engine, day):
    lab = Lab(api, engine, day)

    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            if (
                tz == UTC
            ):  # Login lifetime and message timestamps remain wall-clock time.
                return datetime.now(UTC)
            date_time = datetime.combine(
                lab.today, datetime.min.time(), tzinfo=ZoneInfo(ZONE)
            )
            return date_time.replace(hour=12).astimezone(tz)

    def blocked(*args, **kwargs):
        raise AssertionError("No external services permitted in evaluations")

    with ExitStack() as stack:
        for obj, attr, value in (
            (intelligence, "datetime", Clock),
            (workflow, "datetime", Clock),
            (gateway, "enabled", lambda *a: True),
            (gateway, "config", lambda *a: ("simulated", "", "")),
            (gateway, "provider", blocked),
            (gateway, "generate", lab.generate),
            (gateway, "embed", lab.embed),
        ):
            stack.enter_context(patch.object(obj, attr, value))
        yield lab


@contextmanager
def no_network():
    """Fail this in-process SQLite replay on DNS or socket attempts, even if caught."""
    attempted = False

    def blocked(*args, **kwargs):
        nonlocal attempted
        attempted = True
        raise PermissionError("Offline evaluation denied network access")

    with ExitStack() as stack:
        for name in (
            "getaddrinfo",
            "gethostbyname",
            "gethostbyname_ex",
            "create_connection",
        ):
            stack.enter_context(patch.object(socket, name, blocked))
        for name in ("connect", "connect_ex", "sendto"):
            stack.enter_context(patch.object(socket.socket, name, blocked))
        yield
    if attempted:
        raise RuntimeError("Unexpected network access during offline evaluation")


@contextmanager
def disposable(day):
    # Deliberately ignore DATABASE_URL, TEST_DATABASE_URL and all configured providers.
    with no_network(), TemporaryDirectory(prefix="autohealth-eval-") as directory:
        engine = create_engine(f"sqlite:///{Path(directory) / 'synthetic.sqlite'}")
        credentials = {"username": "synthetic", "password": "offline-fixture-only"}

        def session():
            with Session(engine) as db:
                yield db

        try:
            Base.metadata.create_all(engine)
            with Session(engine) as db:
                bootstrap(db, **credentials)
            with (
                patch.dict(app.dependency_overrides, {get_db: session}),
                TestClient(app, base_url="http://testserver/api/v1/") as api,
                sandbox(api, engine, day) as lab,
            ):
                login = api.post("auth/login", json=credentials)
                login.raise_for_status()
                api.headers["Authorization"] = "Bearer " + login.json()["access_token"]
                yield lab
        finally:
            engine.dispose()
