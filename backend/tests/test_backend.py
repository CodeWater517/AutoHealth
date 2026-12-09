from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

from conftest import LOGIN
from sqlalchemy.orm import Session

from app.bootstrap import bootstrap
from app.models import User

COMMON = {"date": "2026-12-09", "timezone": "Asia/Shanghai"}
HEALTH = {**COMMON, "name": "体重", "measure": "体重", "amount": 70}


def op(kind="health", data=None, **kwargs):
    return dict(
        {
            "id": str(uuid4()),
            "kind": kind,
            "data": HEALTH if data is None else data,
            "base_version": 0,
            "op_id": str(uuid4()),
            "deleted": False,
        },
        **kwargs,
    )


def push(api, *ops, cursor=0, status=200):
    r = api.post("sync", json={"cursor": cursor, "mutations": list(ops)})
    assert r.status_code == status, r.text
    return r.json()


def test_account_and_throttle(engine, client):
    with Session(engine) as db:
        bootstrap(db, LOGIN["username"], "a-different-password")
        assert db.get(User, 1).password_hash.startswith("$argon2id$")
    assert client.post("auth/login", json=LOGIN).is_success
    assert client.get("export").status_code == 401
    assert client.post("auth/register", json=LOGIN).status_code == 404
    assert (
        LOGIN["password"]
        not in client.post("auth/login", json={"password": LOGIN["password"]}).text
    )
    for _ in range(5):
        assert (
            client.post("auth/login", json=dict(LOGIN, password="wrong")).status_code
            == 401
        )
    assert client.post("auth/login", json=LOGIN).status_code == 429


def test_refresh_rotation_and_logout(client):
    tokens = client.post("auth/login", json=LOGIN).json()

    def refresh():
        return client.post(
            "auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        )

    with ThreadPoolExecutor(2) as pool:
        responses = list(pool.map(lambda _: refresh(), range(2)))
    assert sorted(r.status_code for r in responses) == [200, 401]
    new = next(r.json() for r in responses if r.is_success)
    client.headers["Authorization"] = "Bearer " + tokens["access_token"]
    assert client.get("export").status_code == 401
    client.headers["Authorization"] = "Bearer " + new["access_token"]
    assert client.get("export").json()["records"] == []
    assert client.post("auth/logout").is_success
    assert client.get("export").status_code == 401
    assert (
        client.post(
            "auth/refresh", json={"refresh_token": new["refresh_token"]}
        ).status_code
        == 401
    )


def test_idempotent_conflicts_and_tombstone(api):
    first = op()
    created = push(api, first)
    assert created["cursor"] == 1
    assert created["changes"][0]["version"] == 1
    stale = op(id=first["id"], data=dict(HEALTH, amount=71))
    conflict = push(api, stale, cursor=1)
    assert conflict["results"][0]["status"] == "conflict"
    assert conflict["changes"] == []
    delete = op(id=first["id"], base_version=1, deleted=True, data={})
    deleted = push(api, delete, cursor=1)
    assert deleted["changes"] == [
        dict(created["changes"][0], version=2, deleted=True, data={})
    ]
    assert (
        push(api, first, stale)["results"] == created["results"] + conflict["results"]
    )
    assert push(api, op(id=first["id"], base_version=1))["results"][0]["record"][
        "deleted"
    ]
    push(api, op(), dict(first, data=dict(HEALTH, amount=99)), status=409)
    assert len(api.get("export").json()["records"]) == 1
    push(api, cursor=3, status=409)


def test_serial_writers_and_pagination(api):
    item = op()
    with ThreadPoolExecutor(4) as pool:
        assert len({str(r) for r in pool.map(lambda _: push(api, item), range(4))}) == 1
        writes = list(
            pool.map(
                lambda i: push(
                    api, op(id=item["id"], base_version=1, data=dict(HEALTH, amount=i))
                ),
                range(1, 5),
            )
        )
    assert sum(r["results"][0]["status"] == "applied" for r in writes) == 1
    page = push(api, *(op() for _ in range(100)))
    assert page["has_more"] and len(page["changes"]) == page["cursor"] == 100
    rest = push(api, cursor=100)
    assert len(rest["changes"]) == 2 and rest["cursor"] == 102 and not rest["has_more"]
    push(api, *(op() for _ in range(101)), status=422)


def test_validation_atomicity(api):
    for bad in [
        op(data=dict(HEALTH, **{k: v}))
        for k, v in [
            ("date", "2026-02-29"),
            ("amount", True),
            ("amount", -1),
            ("timezone", "Bad/Zone"),
            ("measuredTime", "25:99"),
            ("amount", "1"),
            ("surprise", "x"),
        ]
    ] + [
        op("profile", {}),
        op("goal", {"goal": "x"}),
        op("plan", {"title": "x"}),
        op("workout", {**COMMON, "name": "run", "sets": -1}),
        op("nutrition", {**COMMON, "name": "egg", "protein": -1}),
        op("exercise", {"name": "  "}),
        op(base_version=True),
    ]:
        push(api, op(), bad, status=422)
    assert push(api)["cursor"] == 0


def test_statistics_and_units(api):
    push(
        api,
        op(data=dict(HEALTH, measuredTime="06:30")),
        op(data=dict(HEALTH, amount=90)),
        op("nutrition", {**COMMON, "name": "milk", "protein": 3, "amount": 130}),
        op("nutrition", {**COMMON, "name": "egg", "protein": 6, "amount": 70}),
        op(
            "workout",
            {
                **COMMON,
                "name": "squat",
                "setDetails": [
                    {"weight": 50, "reps": 5},
                    {"weight": 55, "reps": 4, "rpe": 7},
                ],
            },
        ),
        op("workout", {**COMMON, "name": "run", "duration": 20, "distance": 3}),
        op(
            "workout",
            {
                **COMMON,
                "date": "2026-12-02",
                "name": "bench",
                "amount": 10,
                "sets": 3,
                "reps": 5,
            },
        ),
    )

    def stats(days):
        return api.get(f"analytics?days={days}&end=2026-12-09").json()

    week = stats(7)
    assert week["training_days"] == 1 and week["volume_kg"] == 470
    assert week["distance_m"] == 3000 and week["duration_seconds"] == 1200
    assert week["daily_health"]["2026-12-09"]["体重"] == 70
    assert week["nutrition"] == {
        "kcal": 200,
        "protein_g": 9,
        "fat_g": None,
        "carbs_g": None,
    }
    assert stats(30)["volume_kg"] == 620 and stats(30)["training_days"] == 2
    export = api.get("export").json()
    assert export["history"][0]["measured_at"] == "2026-12-08T22:30:00Z"


def test_crud_and_version_history(api):
    profile = {
        "name": "A",
        "height_cm": "178",
        "birthday": "",
        "gender": "",
        "work_activity": "",
    }
    assert (
        api.put("profile", json={"data": profile, "base_version": 0}).status_code == 200
    )
    assert api.get("profile").json()["data"] == profile
    for path, data in [
        ("goals", {"goal": "run", "adopted_goal": None}),
        (
            "plans",
            {
                "title": "A",
                "goal": "B",
                "status": "draft",
                "exercises": [{"name": "bench", "sets": 2, "reps": 5}],
            },
        ),
        ("exercises", {"name": "squat"}),
        ("health", HEALTH),
        ("workouts", {**COMMON, "name": "run", "duration": 10}),
        ("nutrition", {**COMMON, "name": "rice"}),
    ]:
        row = api.post(path, json={"data": data}).json()
        assert row["version"] == 1
        url = f"{path}/{row['id']}"
        assert api.get(url).json() == row
        assert (
            api.put(url, json={"data": data, "base_version": 1}).json()["version"] == 2
        )
        assert api.delete(url + "?base_version=1").status_code == 409
        assert api.delete(url + "?base_version=2").is_success
        assert api.get(url).status_code == 404
        assert api.get(path).json() == []
    assert len(api.get("export").json()["history"]) == 19
    assert push(api)["cursor"] == 19


def test_protocol_singleton_ids(api):
    goal_id = "00000000-0000-4000-8000-000000000002"
    profile_id = "00000000-0000-4000-8000-000000000001"
    rows = push(
        api,
        op("goal", {"goal": "train"}, id=goal_id),
        op(
            "profile",
            {
                "name": "",
                "height_cm": "",
                "birthday": "",
                "gender": "",
                "work_activity": "",
            },
            id=profile_id,
        ),
    )
    assert [r["id"] for r in rows["changes"]] == [goal_id, profile_id]


def test_set_requires_weight_and_unknown_summary_is_not_zero(api):
    workout = {**COMMON, "name": "squat"}
    push(api, op("workout", {**workout, "setDetails": [{"reps": 5}]}), status=422)
    push(api, op("workout", {**workout, "sets": 1, "reps": 5}))
    assert api.get("analytics?end=2026-12-09").json()["volume_kg"] is None
    push(api, op("workout", {**workout, "setDetails": [{"reps": 5, "weight": 0}]}))
    assert api.get("analytics?end=2026-12-09").json()["volume_kg"] == 0


def test_session_expirations_and_storage(client, engine, monkeypatch):
    from sqlalchemy import select

    from app import auth
    from app.models import LoginSession

    now = 1732050800
    monkeypatch.setattr(auth, "time", lambda: now)
    response = client.post("auth/login", json=LOGIN)
    assert response.headers["Cache-Control"] == "no-store"
    tokens = response.json()
    with Session(engine) as db:
        row = db.scalar(select(LoginSession))
        assert (
            row.access_hash != tokens["access_token"]
            and row.refresh_hash != tokens["refresh_token"]
        )
    client.headers["Authorization"] = "Bearer " + tokens["access_token"]
    assert client.get("export").is_success
    now += 900
    assert client.get("export").status_code == 401
    now += 30 * 86400
    assert (
        client.post(
            "auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        ).status_code
        == 401
    )


def test_public_health_and_schema_contract(client):
    assert client.get("http://testserver/healthz").json() == {"status": "ok"}
    from app.main import app

    spec = app.openapi()
    definitions = spec["components"]["schemas"]
    assert "Workout" in definitions and "Detail" in definitions
    assert "changes" in definitions["SyncResponse"]["properties"]
    assert "security" in spec["paths"]["/api/v1/sync"]["post"]


def test_rejects_invalid_and_nonexistent_local_times(api):
    push(
        api,
        op(
            data=dict(
                HEALTH,
                timezone="America/New_York",
                date="2026-03-08",
                measuredTime="02:30",
            )
        ),
        status=422,
    )
    push(api, op(data=dict(HEALTH, notes="never\x00persist")), status=422)
    assert api.get("analytics?end=2026-12-09&timezone=Not/AZone").status_code == 422


def test_refresh_during_logout_does_not_resurrect_login(client):
    from fastapi import Request
    from fastapi.security import HTTPAuthorizationCredentials

    from app.auth import DB, current_user
    from app.main import app

    tokens = client.post("auth/login", json=LOGIN).json()
    client.headers["Authorization"] = "Bearer " + tokens["access_token"]
    refreshed = {}

    def refresh_before_logout(request: Request, db: DB):
        authenticated = current_user(
            request,
            db,
            HTTPAuthorizationCredentials(
                scheme="Bearer", credentials=tokens["access_token"]
            ),
        )
        refreshed.update(
            client.post(
                "auth/refresh", json={"refresh_token": tokens["refresh_token"]}
            ).json()
        )
        return authenticated

    app.dependency_overrides[current_user] = refresh_before_logout
    try:
        assert client.post("auth/logout").is_success
    finally:
        del app.dependency_overrides[current_user]
    client.headers["Authorization"] = "Bearer " + refreshed["access_token"]
    assert client.get("export").status_code == 401


def test_initial_pull_and_durable_history(api, engine):
    assert api.post("sync", json={}).json() == {
        "results": [],
        "changes": [],
        "cursor": 0,
        "cursor_key": None,
        "has_more": False,
    }
    first = op()
    original = push(api, first)
    engine.dispose()
    assert api.post("sync", json={}).json()["changes"] == original["changes"]
    assert push(api, first) == original


def test_reused_cursor_after_restore_rejects_writes_before_reconciliation(api, engine):
    from datetime import timedelta

    from app.models import Change

    first = push(api, op())
    checkpoint = {"cursor": 1, "cursor_key": first["cursor_key"]}
    assert len(first["cursor_key"]) == 64
    assert api.post("sync", json=checkpoint).json()["changes"] == []
    assert api.get("export").json()["cursor_key"] == first["cursor_key"]
    with Session(engine) as db:
        db.get(Change, (1, 1)).changed_at += timedelta(seconds=1)
        db.commit()
    push(api, op())
    rejected = api.post("sync", json={**checkpoint, "mutations": [op()]})
    assert rejected.status_code == 409
    assert rejected.json()["detail"] == "Sync history changed"
    assert push(api)["cursor"] == 2


def test_first_migration_and_bootstrap_cli(tmp_path, monkeypatch):
    import os
    import subprocess
    import sys

    from sqlalchemy import create_engine

    url = f"sqlite:///{tmp_path}/migration.db"
    monkeypatch.setenv("DATABASE_URL", url)
    monkeypatch.setenv("APP_ENV", "test")
    monkeypatch.setenv("ADMIN_USERNAME", LOGIN["username"])
    monkeypatch.setenv("ADMIN_PASSWORD", LOGIN["password"])

    def invoke(*args):
        result = subprocess.run(
            [sys.executable, "-m", *args],
            capture_output=True,
            text=True,
            env=os.environ,
            check=True,
        )
        assert LOGIN["password"] not in result.stdout + result.stderr

    invoke("alembic", "upgrade", "0001")
    invoke("app.bootstrap")
    invoke("app.bootstrap")
    engine = create_engine(url)
    with Session(engine) as db:
        assert db.get(User, 1).username == LOGIN["username"]
    engine.dispose()
    invoke("alembic", "downgrade", "base")


def test_session_and_exercise_aggregation_and_known_days(api):
    gym = str(uuid4())
    other = str(uuid4())
    push(
        api,
        op(
            "workout",
            {
                **COMMON,
                "name": "bench",
                "sessionId": gym,
                "sets": 2,
                "amount": 60,
                "reps": 8,
            },
        ),
        op(
            "workout",
            {
                **COMMON,
                "name": "bench",
                "sessionId": other,
                "setDetails": [{"weight": 65, "reps": 6}],
            },
        ),
        op(
            "workout",
            {
                **COMMON,
                "name": "squat",
                "sessionId": gym,
                "sets": 1,
                "amount": 90,
                "reps": 4,
            },
        ),
        op("nutrition", {**COMMON, "name": "egg", "protein": 6, "amount": 90}),
        op("nutrition", {**COMMON, "name": "egg", "amount": 90}),
        op(
            "nutrition", {**COMMON, "name": "rice", "date": "2026-12-07", "amount": 120}
        ),
        op(data=dict(HEALTH, amount=80, measuredTime="09:00")),
        op(data=dict(HEALTH, amount=70, measuredTime="10:00")),
        op(data=dict(HEALTH, amount=72, date="2026-12-03")),
        op(data=dict(HEALTH, amount=75, date="2026-12-02")),
    )
    result = api.get("analytics?days=7&end=2026-12-09").json()
    assert result["sessions"] == 2 and result["training_days"] == 1
    assert result["by_exercise"]["bench"] == {"volume_kg": 1350, "sets": 3}
    assert result["by_exercise"]["squat"] == {"volume_kg": 360, "sets": 1}
    assert result["nutrition_daily_mean"] == {
        "kcal": 150,
        "protein_g": 6,
        "carbs_g": None,
        "fat_g": None,
    }
    assert result["weight_mean_7d_kg"] == 71
    assert abs(result["weight_change_percent"] - (-4 / 75 * 100)) < 1e-9
    month = api.get("analytics?days=30&end=2026-12-09").json()
    assert month["weight_mean_7d_kg"] == 71
    assert abs(month["weight_change_percent"] - (-4 / 75 * 100)) < 1e-9


def test_recovery_baseline_uses_daily_last_reading_and_unknowns(api):
    def reading(measure, amount, day, time=None):
        return op(
            data=dict(
                HEALTH,
                name=measure,
                measure=measure,
                amount=amount,
                date=day,
                measuredTime=time,
            )
        )

    push(
        api,
        reading("静息心率", 58, "2026-12-05"),
        reading("静息心率", 62, "2026-12-09", "07:30"),
        reading("静息心率", 98, "2026-12-09", "07:00"),
        reading("静息心率", 56, "2026-12-02"),
        reading("静息心率", 54, "2026-11-26"),
        reading("静息心率", 82, "2026-11-25"),
        reading("睡眠时长", 7.5, "2026-12-07"),
    )
    data = api.get("analytics?days=7&end=2026-12-09").json()
    assert len(data["daily_health"]) == 3
    assert data["recovery"]["静息心率"] == {
        "mean_7d": 60,
        "previous_mean_7d": 55,
        "delta": 5,
        "days": 2,
        "previous_days": 2,
    }
    assert data["recovery"]["睡眠时长"]["mean_7d"] == 7.5
    assert data["recovery"]["睡眠时长"]["delta"] is None
    assert data["recovery"]["心率变异性"]["mean_7d"] is None
