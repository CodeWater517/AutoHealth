from copy import deepcopy
from uuid import uuid4

import pytest


def meal():
    ranges = {
        "amount": [104, 130, 156],
        "protein": [1.9, 2.4, 2.9],
        "carbs": [22.9, 28.6, 34.3],
        "fat": [0.2, 0.2, 0.3],
    }
    item = {
        "name": "米饭",
        "foodId": "168930",
        "portion": "米饭 100g",
        "originalName": "白饭",
        "originalGrams": 100,
        "confidence": "high",
        "basis": "photo",
        "grams": [80, 100, 120],
        "ranges": deepcopy(ranges),
    }
    detail = {
        "v": 1,
        "items": [item],
        "complete": True,
        "manualTotals": False,
        "ranges": ranges,
    }
    return {
        "date": "2026-12-09",
        "timezone": "Asia/Shanghai",
        "name": "米饭 100g",
        "amount": 130,
        "protein": 2.4,
        "carbs": 28.6,
        "fat": 0.2,
        "foodDetail": detail,
    }


def op(data, prior=None, version=0):
    return {
        "id": prior["id"] if prior else str(uuid4()),
        "op_id": str(uuid4()),
        "data": data,
        "kind": "nutrition",
        "base_version": version,
    }


def sync(api, *ops, status=200):
    response = api.post("sync", json={"mutations": list(ops)})
    assert response.status_code == status
    return response.json()


def test_one_meal_sync_retry_legacy_and_export(api):
    data = meal()
    legacy = {k: v for k, v in data.items() if k != "foodDetail"}
    current = op(data)
    resp = sync(api, current, op(legacy))
    assert [r["data"] for r in resp["changes"]] == [data, legacy]
    assert sync(api, current)["changes"] == resp["changes"]
    updated = sync(api, op(legacy | {"notes": "核对"}, current, 1))["changes"][-1][
        "data"
    ]
    assert updated["foodDetail"] == data["foodDetail"]
    corrected = sync(api, op(legacy | {"amount": 160}, current, 2))["changes"][-1][
        "data"
    ]
    assert corrected["foodDetail"]["manualTotals"]
    assert any(r["data"] == corrected for r in api.get("export").json()["records"])


def test_unknown_weight_partial_and_user_totals(api):
    data = meal()
    detail = data["foodDetail"]
    detail["items"].append({"name": "凉菜", "basis": "unknown", "confidence": "low"})
    detail.update(complete=False, ranges=None)
    for k in ("amount", "protein", "carbs", "fat"):
        data.pop(k)
    assert sync(api, op(data))["changes"][0]["data"] == data
    sync(api, op(data | {"protein": 7}), status=422)
    detail["manualTotals"] = True
    sync(api, op(data | {"protein": 7}))


@pytest.mark.parametrize(
    "key,value",
    [
        ("grams", [100, 90, 120]),
        ("grams", [0, 100, 120]),
        ("grams", [80, 100, 10001]),
        ("basis", "weighed"),
        ("basis", "unknown"),
        ("originalGrams", 20),
        ("confidence", "invalid"),
        ("foodId", None),
        ("ranges", None),
        ("jpeg", "bad"),
    ],
)
def test_inconsistent_item_rejected(api, key, value):
    data = meal()
    data["foodDetail"]["items"][0][key] = value
    sync(api, op(data), status=422)


def test_bad_totals_and_rollback(api):
    for key, value in [
        ("amount", [80, 130, 200]),
        ("fat", [0.3, 0.2, 0.2]),
        ("carbs", [1, 2]),
    ]:
        data = meal()
        data["foodDetail"]["ranges"][key] = value
        sync(api, op(meal()), op(data), status=422)
    sync(api, op(meal() | {"amount": 5}), status=422)
    data = meal()
    data["foodDetail"]["complete"] = False
    sync(api, op(data), status=422)
    assert not sync(api)["changes"]
