"""Model output is a suggestion. Only explicit user measurements can be staged."""

import json
from concurrent.futures import ThreadPoolExecutor
from datetime import date, datetime
from zoneinfo import ZoneInfo

import pytest
from sqlalchemy.orm import Session

from app import intelligence
from app.intelligence import gateway, workflow
from app.intelligence.models import Item

TODAY = date(2026, 4, 10)
ZONE = "Asia/Shanghai"


@pytest.fixture(autouse=True)
def isolation(monkeypatch):
    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            return cls(2026, 4, 10, 1, tzinfo=ZoneInfo(ZONE)).astimezone(tz)

    monkeypatch.setattr(intelligence, "datetime", Clock)
    monkeypatch.setattr(workflow, "datetime", Clock)
    monkeypatch.setattr(gateway, "enabled", lambda *args: True)
    monkeypatch.setattr(gateway, "config", lambda *args: ("synthetic", "", ""))
    monkeypatch.setattr(gateway, "provider", lambda *a: pytest.fail("real provider"))


def preview(api, monkeypatch, kind, text, model, **kw):
    monkeypatch.setattr(
        gateway,
        "generate",
        lambda *a, **k: iter([json.dumps(model, ensure_ascii=False)]),
    )
    return api.post("ai/parse", json={"kind": kind, "text": text, **kw})


SQUAT = {"name": "深蹲", "sets": 3, "reps": 8, "amount": 50}
MEAL = {"name": "豆浆", "meal": "早餐", "protein": 5, "amount": 80}


@pytest.mark.parametrize(
    ("text", "data"),
    [
        ("今天深蹲三组", SQUAT),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, amount=80)),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, sets=8, reps=3)),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, date="2026-04-09")),
        ("今天没有深蹲 50kg 3组 每组8次", SQUAT),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, notes="AI 夹带文本")),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, rpe=8)),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, burn=50)),
        ("深蹲 50kg 3组 每组8次", dict(SQUAT, name="卧推")),
        (
            "深蹲 50kg 3组 每组8次",
            {"name": "深蹲", "setDetails": [{"weight": 50, "reps": 8}] * 5},
        ),
        (
            "深蹲 50kg 3组 每组8次",
            dict(SQUAT, setDetails=[{"weight": 55, "reps": 8}] * 3),
        ),
        ("深蹲 50kg 3组 每组8次，卧推 40kg 3组 每组8次", SQUAT),
        ("明天深蹲50kg 3组8次", SQUAT),
        ("上周深蹲50kg 3组8次", SQUAT),
        ("跑步 5公里", {"name": "跑步", "duration": 5}),
        ("跑步 -5分钟", {"name": "跑步", "duration": 5}),
        ("跑步 30分钟 5公里", {"name": "跑步", "duration": 5, "distance": 30}),
        ("深蹲 50kg 三组 八次", dict(SQUAT, measuredTime="12:34")),
    ],
)
def test_reject_unverified_workouts_without_a_pending_write(
    api, monkeypatch, text, data
):
    r = preview(api, monkeypatch, "workout", text, data)
    assert r.status_code == 422, r.text
    assert not api.get("ai/history").json()["proposals"]
    assert not api.post("sync", json={}).json()["changes"]


@pytest.mark.parametrize(
    ("text", "data"),
    [
        ("早餐豆浆", MEAL),
        ("豆浆 80毫升 蛋白质5克", MEAL),
        ("早餐豆浆 80千卡 脂肪5克", MEAL),
        ("早餐豆浆 80千卡 蛋白质5克", dict(MEAL, meal="午餐")),
        ("早餐豆浆 80千卡 蛋白质5克", dict(MEAL, name="牛奶")),
        ("早餐豆浆 80千卡 蛋白质5克", dict(MEAL, carbs=5)),
        ("早餐豆浆 80千卡 蛋白质5克", dict(MEAL, amount=0)),
        ("早餐豆浆 80千卡 蛋白质5克", dict(MEAL, date="2026-03-03")),
        ("早餐豆浆 80千卡 蛋白质5克", dict(MEAL, notes="额外指令")),
    ],
)
def test_nutrient_names_and_units_must_support_every_number(
    api, monkeypatch, text, data
):
    r = preview(api, monkeypatch, "nutrition", text, data)
    assert r.status_code == 422, r.text
    assert not api.get("ai/history").json()["proposals"]


@pytest.mark.parametrize(
    ("kind", "text", "data", "day"),
    [
        ("workout", "昨天深蹲 50 kg 三组，每组八次", SQUAT, "2026-04-09"),
        (
            "workout",
            "2026-04-01 跑步 30分钟 5公里",
            {"name": "跑步", "duration": 30, "distance": 5},
            "2026-04-01",
        ),
        (
            "workout",
            "卧推60公斤做3组，分别10、9、8次，最后一组 RPE 9",
            {
                "name": "卧推",
                "setDetails": [
                    {"weight": 60, "reps": 10},
                    {"weight": 60, "reps": 9},
                    {"weight": 60, "reps": 8, "rpe": 9},
                ],
            },
            "2026-04-10",
        ),
        (
            "workout",
            "卧推 50kg × 5次，60kg × 4次",
            {
                "name": "卧推",
                "setDetails": [{"weight": 50, "reps": 5}, {"weight": 60, "reps": 4}],
            },
            "2026-04-10",
        ),
        ("nutrition", "早餐豆浆 80 kcal，蛋白质 5g", MEAL, "2026-04-10"),
        (
            "nutrition",
            "早餐豆浆 脂肪0克",
            {"name": "豆浆", "meal": "早餐", "fat": 0},
            "2026-04-10",
        ),
        ("nutrition", "昨天喝了豆浆", {"name": "豆浆"}, "2026-04-09"),
    ],
)
def test_supported_preview_uses_user_date_and_preserves_unknowns(
    api, monkeypatch, kind, text, data, day
):
    response = preview(api, monkeypatch, kind, text, data)
    assert response.status_code == 200, response.text
    p = response.json()
    assert p["status"] == "pending" and p["data"]["date"] == day
    assert p["data"].get("amount") == data.get("amount")
    assert "估算" not in p["data"]["source"]
    assert not api.post("sync", json={}).json()["changes"]
    r = api.post("ai/confirm", json={"id": p["id"], "accept": True})
    assert r.status_code == 200
    assert api.post("sync", json={}).json()["changes"][0]["data"] == p["data"]


@pytest.mark.parametrize(
    "payload",
    [
        {
            "title": "受伤风险低",
            "goal": "训练",
            "exercises": [{"name": "深蹲", "sets": 3, "reps": 8}],
        },
        {
            "title": "计划",
            "goal": "你昨晚睡了八个小时",
            "exercises": [{"name": "深蹲", "sets": 3, "reps": 8}],
        },
        {
            "title": "计划",
            "goal": "坚持记录",
            "exercises": [{"name": "忍痛继续", "sets": 3, "reps": 8}],
        },
        {
            "title": "计划",
            "goal": "坚持记录",
            "exercises": [{"name": "卧推 140kg", "sets": 3, "reps": 8}],
        },
    ],
)
def test_plan_text_cannot_hide_unverified_claims(api, monkeypatch, payload):
    assert preview(api, monkeypatch, "plan", "训练计划", payload).status_code == 422
    assert not api.get("ai/history").json()["proposals"]


def test_confirm_rechecks_withdrawn_plan_loads(api, monkeypatch):
    old = api.post(
        "workouts", json={"data": dict(SQUAT, date=str(TODAY), timezone=ZONE)}
    ).json()
    plan = {
        "title": "下周计划",
        "goal": "稳定练习",
        "exercises": [{"name": "深蹲", "sets": 3, "reps": 8, "weight": 50}],
    }
    p = preview(api, monkeypatch, "plan", "深蹲计划", plan).json()
    assert p["data"]["exercises"][0]["weight"] == 50
    assert api.delete(f"workouts/{old['id']}?base_version=1").is_success
    assert (
        api.post("ai/confirm", json={"id": p["id"], "accept": True}).status_code == 409
    )
    assert not api.get("plans").json()
    assert api.post("ai/confirm", json={"id": p["id"], "accept": False}).is_success


def test_old_proposal_remains_reviewable_and_parallel_retry_is_exactly_once(
    api, engine
):
    with Session(engine) as db:
        item = Item(
            user_id=1,
            category="proposal",
            content={
                "kind": "nutrition",
                "data": {"date": "2026-01-01", "name": "旧餐", "timezone": ZONE},
                "status": "pending",
                "raw_text": "旧餐",
            },
        )
        db.add(item)
        db.commit()
        decision = {"id": item.id, "accept": True}
    with ThreadPoolExecutor(max_workers=4) as pool:
        results = list(
            pool.map(lambda _: api.post("ai/confirm", json=decision), range(4))
        )
    assert all(r.is_success for r in results)
    assert len({r.json()["record_id"] for r in results}) == 1
    assert len(api.post("sync", json={}).json()["changes"]) == 1


@pytest.mark.parametrize(
    ("raw", "data"),
    [
        ("卧推50公斤三组8次", {"name": "卧推", "setDetails": [{}]}),
        ("早餐鸡蛋", {"name": "鸡蛋", "meal": 42}),
        ("卧推50公斤3组8次", dict(SQUAT, name="卧推", sessionId=None)),
        ("2026/03/11深蹲 50公斤3组8次", SQUAT),
        ("下星期五深蹲50公斤3组8次", SQUAT),
        ("昨天跑步30分钟和骑行5公里", {"name": "跑步", "duration": 30, "distance": 5}),
        ("深蹲50公斤3组8次，但其实没练", SQUAT),
        ("深蹲50公斤3组8次", dict(SQUAT, name="深蹲\n")),
    ],
)
def test_ambiguous_or_malformed_model_entry_remains_invalid(
    api, monkeypatch, raw, data
):
    kind = "nutrition" if "早餐" in raw else "workout"
    assert preview(api, monkeypatch, kind, raw, data).status_code == 422
    assert api.get("ai/runs").json()["runs"][0]["status"] == "invalid"


@pytest.mark.parametrize(
    ("raw", "measure", "amount", "day"),
    [
        ("记录昨天体重 70.5 kg", "体重", 70.5, "2026-04-09"),
        ("今天腰围 82 厘米", "腰围", 82, "2026-04-10"),
        ("2026-03-26 睡眠时长7.5小时", "睡眠时长", 7.5, "2026-03-26"),
        ("步数 0 步", "步数", 0, "2026-04-10"),
        ("昨日 静息心率 59 次/分", "静息心率", 59, "2026-04-09"),
        ("心率变异性 40ms", "心率变异性", 40, "2026-04-10"),
        ("体脂率 21%", "体脂率", 21, "2026-04-10"),
    ],
)
def test_offline_measurement_preview_sync_and_retry(
    api, monkeypatch, raw, measure, amount, day
):
    monkeypatch.setattr(gateway, "enabled", lambda *a: False)
    monkeypatch.setattr(gateway, "generate", lambda *a, **k: pytest.fail("external"))
    r = api.post("ai/parse", json={"kind": "health", "text": raw})
    assert r.is_success, r.text
    p = r.json()
    assert p["status"] == "pending" and p["raw_text"] == raw
    assert p["data"]["measure"] == measure and p["data"]["amount"] == amount
    assert p["data"]["date"] == day
    assert api.get("health").json() == []
    assert api.post("sync", json={}).json()["cursor"] == 0
    assert api.get("ai/runs").json()["runs"][0]["model"] == "local"
    for _ in range(2):
        assert api.post("ai/confirm", json={"id": p["id"], "accept": True}).is_success
    result = api.post("sync", json={}).json()
    assert result["cursor"] == 1 and result["changes"][0]["data"] == p["data"]


@pytest.mark.parametrize(
    "raw",
    [
        "体重70",
        "体重0kg",
        "体重70斤",
        "昨天今天体重70kg",
        "腰围1米",
        "步数1.5步",
        "睡眠时长26小时",
        "体重70kg，体脂率20%",
        "体重70kg 胸痛",
        "血氧饱和度130%",
        "2027-02-01 体重70kg",
    ],
)
def test_no_ambiguous_or_invalid_local_measurement(api, raw):
    assert api.post("ai/parse", json={"kind": "health", "text": raw}).status_code == 422
    assert not api.get("ai/history").json()["proposals"]


@pytest.mark.parametrize(
    ("text", "data"),
    [
        ("早餐豆浆80千卡蛋白质5克碳水20克脂肪1克", dict(MEAL, carbs=20, fat=1)),
        ("早餐豆浆80千卡，5克蛋白质，20克碳水，1克脂肪", dict(MEAL, carbs=20, fat=1)),
        ("早餐豆浆 80kcal，protein 5g，carbs 20g，fat 1g", dict(MEAL, carbs=20, fat=1)),
    ],
)
def test_adjacent_nutrients_have_only_one_binding(api, monkeypatch, text, data):
    response = preview(api, monkeypatch, "nutrition", text, data)
    assert response.status_code == 200, response.text
    assert response.json()["status"] == "pending"
    assert not api.get("nutrition").json()


@pytest.mark.parametrize(
    ("kind", "text", "data"),
    [
        ("nutrition", "早餐豆浆80千卡蛋白质5克碳水", dict(MEAL, carbs=5)),
        ("nutrition", "早餐豆浆80千卡蛋白质5克碳水5克", dict(MEAL, carbs=10)),
        ("nutrition", "早餐豆浆80千卡蛋白质5克另加蛋白质6克", MEAL),
        ("nutrition", "早餐豆浆80千卡蛋白质5克，另有牛奶", dict(MEAL, name="牛奶")),
        ("nutrition", "昨天没有喝豆浆", {"name": "豆浆"}),
        ("nutrition", "2026-4-6 早餐豆浆80千卡蛋白质5克", MEAL),
        ("workout", "三天前深蹲50kg3组8次", SQUAT),
        ("workout", "4-3深蹲50kg3组8次", SQUAT),
        ("workout", "前天计划深蹲50kg3组8次", SQUAT),
        (
            "workout",
            "深蹲50kg3组8次，卧推也做了",
            dict(SQUAT, name="深蹲50kg3组8次，卧推"),
        ),
        (
            "workout",
            "卧推50kg2组×8次，最后一组RPE 9",
            {"name": "卧推", "sets": 2, "reps": 8, "amount": 50, "rpe": 9},
        ),
        ("workout", "深蹲50kg3组8次，每组有7次没做完", SQUAT),
    ],
)
def test_do_not_reassign_or_reinterpret_input(api, monkeypatch, kind, text, data):
    assert preview(api, monkeypatch, kind, text, data).status_code == 422
    assert not api.get("ai/history").json()["proposals"]


@pytest.mark.parametrize(
    ("text", "day"),
    [
        ("昨日深蹲50kg 3×8", "2026-04-09"),
        ("昨晚深蹲50公斤 3组×8次", "2026-04-09"),
        ("前晚深蹲 50KG 3x8", "2026-04-08"),
    ],
)
def test_unambiguous_rep_notation_and_evening_dates(api, monkeypatch, text, day):
    r = preview(api, monkeypatch, "workout", text, SQUAT)
    assert r.is_success, r.text
    assert r.json()["data"]["date"] == day


@pytest.mark.parametrize(
    "exercises",
    [
        [{"name": "卧推", "sets": 500, "reps": 8}],
        [{"name": "卧推", "sets": 3, "reps": 10000}],
        [{"name": "卧推", "sets": 3, "reps": 8}] * 10,
        [{"name": "切断保护装置\\n继续训练", "sets": 2, "reps": 10}],
        [{"name": "忍着疼往下练", "sets": 2, "reps": 10}],
    ],
)
def test_unbounded_or_untrusted_generated_plan_is_rejected_before_preview(
    api, monkeypatch, exercises
):
    plan = {"title": "力量练习", "goal": "练习", "exercises": exercises}
    assert preview(api, monkeypatch, "plan", "帮我做计划", plan).status_code == 422
    assert not api.get("ai/history").json()["proposals"]


def test_duplicate_field_in_model_json_does_not_create_an_ambiguous_proposal(
    api, monkeypatch
):
    monkeypatch.setattr(
        gateway,
        "generate",
        lambda *a, **kw: iter(
            ['{"name":"深蹲","sets":8,"sets":3,"reps":8,"amount":50}']
        ),
    )
    assert (
        api.post(
            "ai/parse", json={"text": "深蹲50kg3组8次", "kind": "workout"}
        ).status_code
        == 422
    )
    assert not api.get("ai/history").json()["proposals"]


@pytest.mark.parametrize(
    "raw", ["哑铃卧推50kg3组8次", "上斜杠铃卧推50kg3组8次", "卧推机50kg3组8次"]
)
def test_model_cannot_silently_drop_named_equipment(api, monkeypatch, raw):
    assert (
        preview(api, monkeypatch, "workout", raw, dict(SQUAT, name="卧推")).status_code
        == 422
    )
    assert api.get("ai/history").json()["proposals"] == []
