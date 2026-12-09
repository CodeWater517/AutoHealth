import os
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import Session

from app.bootstrap import bootstrap
from app.db import Base, get_db
from app.main import app

LOGIN = {"username": "owner", "password": "test-only-password"}


@pytest.fixture
def engine(tmp_path):
    url = os.getenv("TEST_DATABASE_URL")
    if url:
        schema = "test_" + uuid4().hex
        admin = create_engine(url)
        with admin.begin() as conn:
            conn.exec_driver_sql(f"CREATE SCHEMA {schema}")
        engine = create_engine(
            url, connect_args={"options": f"-csearch_path={schema},public"}
        )
    else:
        engine = create_engine(f"sqlite:///{tmp_path}/test.db")
    try:
        Base.metadata.create_all(engine, checkfirst=not url)
        with Session(engine) as db:
            bootstrap(db, **LOGIN)
        yield engine
    finally:
        engine.dispose()
        if url:
            with admin.begin() as conn:
                conn.exec_driver_sql(f"DROP SCHEMA {schema} CASCADE")
            admin.dispose()


@pytest.fixture
def client(engine):
    def test_session():
        with Session(engine) as db:
            yield db

    app.dependency_overrides[get_db] = test_session
    try:
        with TestClient(app, base_url="http://testserver/api/v1/") as client:
            yield client
    finally:
        del app.dependency_overrides[get_db]


@pytest.fixture
def api(client):
    tokens = client.post("auth/login", json=LOGIN).json()
    client.headers["Authorization"] = "Bearer " + tokens["access_token"]
    return client
