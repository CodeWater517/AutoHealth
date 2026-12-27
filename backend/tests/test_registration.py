from concurrent.futures import ThreadPoolExecutor

from conftest import LOGIN

from app import auth

PHONE = {"username": "13900000001", "password": "isolated-test-only"}


def test_invitation_rules(api, monkeypatch):
    assert api.get("auth/account").json()["can_invite"]
    code = api.post("auth/invitation").json()
    latest = api.post("auth/invitation").json()
    for invalid in (
        {"username": "invalid"},
        {"password": "short"},
        {"password": " " * 14},
    ):
        assert (
            api.post("auth/register", json=PHONE | latest | invalid).status_code == 422
        )
    assert api.post("auth/register", json=PHONE | code).status_code == 403
    now = auth.time()
    monkeypatch.setattr(auth, "time", lambda: now + 86401)
    assert api.post("auth/register", json=PHONE | latest).status_code == 403


def test_registration_and_isolation(api):
    owner = api.headers["Authorization"]
    code = api.post("auth/invitation").json()
    with ThreadPoolExecutor(2) as pool:
        responses = list(
            pool.map(lambda _: api.post("auth/register", json=PHONE | code), range(2))
        )
    assert sorted(r.status_code for r in responses) == [200, 403]
    tokens = next(r.json() for r in responses if r.status_code == 200)
    api.headers["Authorization"] = "Bearer " + tokens["access_token"]
    assert not api.get("auth/account").json()["can_invite"]
    assert api.post("auth/invitation").status_code == 403
    data = {
        "name": "New",
        "height_cm": "168",
        "birthday": "",
        "gender": "",
        "work_activity": "",
    }
    assert api.put("profile", json={"base_version": 0, "data": data}).is_success
    assert api.post("auth/logout").status_code == 204
    assert api.get("export").status_code == 401
    login = api.post("auth/login", json=PHONE).json()
    api.headers["Authorization"] = "Bearer " + login["access_token"]
    assert api.get("profile").json()["data"] == data
    api.headers["Authorization"] = owner
    assert api.get("profile").status_code == 404
    assert api.get("export").json()["records"] == []
    assert api.post("sync", json={"mutations": []}).json()["changes"] == []
    new = api.post("auth/invitation").json()
    assert api.post("auth/register", json=PHONE | new).status_code == 409
    assert api.post(
        "auth/register", json=PHONE | new | {"username": "13900000002"}
    ).is_success
    for _ in range(5):
        assert (
            api.post("auth/login", json=PHONE | {"password": "bad"}).status_code == 401
        )
    assert api.post("auth/login", json=PHONE).status_code == 429
    assert api.post("auth/login", json=LOGIN).is_success
