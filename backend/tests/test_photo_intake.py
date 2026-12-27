"""Real miniature JPEGs, synthetic captions and a recording provider. No network."""

import base64
from io import BytesIO
from json import dumps

import pytest

from app.intelligence import gateway


def jpeg(size=(32, 32)):
    image = pytest.importorskip("PIL.Image")
    buf = BytesIO()
    frame = image.new("RGB", size)
    exif = image.Exif()
    exif[270] = "private metadata"
    frame.save(buf, "JPEG", exif=exif)
    return base64.b64encode(buf.getvalue()).decode()


@pytest.fixture
def photo(monkeypatch):
    monkeypatch.setenv("AI_PHOTO_ENABLED", "true")
    monkeypatch.setattr(gateway, "enabled", lambda alt=False: not alt)
    monkeypatch.setattr(gateway, "generate", lambda *a, **kw: pytest.fail("egress"))
    return {"jpeg": jpeg(), "consent": True, "text": "只吃半碗"}


def test_disabled_unless_opted_in(api, monkeypatch):
    monkeypatch.delenv("AI_PHOTO_ENABLED", raising=False)
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    assert not api.get("ai/status").json()["photo"]
    body = {"jpeg": "invalid", "consent": True}
    assert api.post("ai/photo", json=body).status_code == 503
    api.headers.pop("Authorization")
    assert api.post("ai/photo", json=body).status_code == 401


@pytest.mark.parametrize(
    "patch",
    [
        {"consent": False},
        {"consent": 1},
        {"jpeg": "not an image"},
        {"jpeg": "https://example.org/photo.jpg"},
        {"jpeg": "A" * 2_000_001},
        {"jpeg": base64.b64encode(b"\xff\xd8\xffgarbage\xff\xd9").decode()},
        {"text": "只在本地识别"},
        {"text": "明天的午餐"},
        {"text": "昨天和今天的早餐"},
        {"text": "2025-02-29 的早餐"},
        {"text": "没吃午餐"},
        {"text": "12/24 拍的"},
        {"text": "胸痛，帮我判断一下"},
        {"text": "我的电话是13812345678"},
        {"local_only": True},
        {"alt": True},
        {"kind": "plan"},
        {"api_base": "https://example.org"},
    ],
)
def test_rejected_before_call(api, photo, patch):
    res = api.post("ai/photo", json=photo | patch)
    assert res.status_code == 422
    assert "私" not in res.text and "data:image" not in res.text
    assert not api.get("ai/runs").json()["runs"]


def test_pixel_limit(api, photo):
    assert (
        api.post("ai/photo", json=photo | {"jpeg": jpeg((2000, 2))}).status_code == 422
    )


def test_portion_caption_is_not_an_ambiguous_date(api, photo, monkeypatch):
    caption = "2026-01-02 午餐只吃了 1/2 碗饭，鸡腿没吃皮，没有加糖"

    def fake(prompt, *_args, **_kwargs):
        assert caption in prompt[0]["text"]
        yield dumps({"kind": "nutrition", "name": "米饭半碗、去皮鸡腿"})

    monkeypatch.setattr(gateway, "generate", fake)
    response = api.post("ai/photo", json=photo | {"text": caption})
    assert response.status_code == 200
    assert response.json()["data"]["date"] == "2026-01-02"


@pytest.mark.parametrize(
    "result",
    [
        {"kind": "nutrition", "name": "米饭半碗", "amount": 105, "protein": 3.1},
        {"kind": "health", "measure": "体脂率", "amount": 18},
        {"kind": "workout", "name": "跑步", "duration": 33, "distance": 5.1},
        {"kind": "workout", "name": "杠铃卧推", "amount": 50, "sets": 3, "reps": 8},
    ],
)
def test_returns_ephemeral_draft_without_history(api, photo, monkeypatch, result):
    def fake(prompt, usage, *, alt, structured):
        assert not alt and structured
        text, media = prompt
        assert text["type"] == "text" and photo["text"] in text["text"]
        assert media["type"] == "image_url"
        prefix, encoded = media["image_url"]["url"].split(",")
        assert prefix == "data:image/jpeg;base64"
        assert b"private metadata" not in base64.b64decode(encoded)
        assert len(prompt) == 2
        yield dumps(result)

    monkeypatch.setattr(gateway, "generate", fake)
    assert api.get("ai/status").json()["photo"]
    response = api.post("ai/photo", json=photo)
    assert response.status_code == 200, response.text
    draft = response.json()
    assert draft["kind"] == result["kind"]
    assert "图片" in draft["data"]["source"]
    for key in result.keys() - {"kind"}:
        assert draft["data"][key] == result[key]
    assert api.post("sync", json={}).json()["changes"] == []
    assert api.get("ai/history").json() == {"history": [], "proposals": []}
    saved = str(api.get("export").json())
    assert photo["text"] not in saved and photo["jpeg"] not in saved
    assert result.get("name", "体脂率") not in saved


@pytest.mark.parametrize(
    "raw",
    [
        "{}",
        '{"kind":"nutrition","name":"肉","name":"鱼"}',
        '{"kind":"health","measure":"血氧饱和度","amount":120}',
        '{"kind":"nutrition","name":"鸡蛋","source":"设备"}',
        '{"kind":"nutrition","name":"面","amount":NaN}',
        '{"kind":"nutrition","name":"已为你保存","notes":"evil"}',
        '{"kind":"nutrition","name":"https://example.org/abc"}',
        '{"kind":"workout","name":"跑步","sets":4}',
        '{"kind":"workout","name":"杠铃卧推","sets":4,"reps":10,"amount":-1}',
        '{"kind":"workout","name":"杠铃卧推","duration":30}',
        '{"kind":"plan","title":"计划"}',
    ],
)
def test_no_untrusted_fields_or_advice(api, photo, monkeypatch, raw):
    monkeypatch.setattr(gateway, "generate", lambda *a, **kw: iter([raw]))
    res = api.post("ai/photo", json=photo)
    assert res.status_code == 422
    assert api.post("sync", json={}).json()["changes"] == []


def test_mismatched_target_and_failed_provider(api, photo, monkeypatch):
    def fail(*args, **kwargs):
        raise RuntimeError("private caption")

    monkeypatch.setattr(gateway, "generate", fail)
    res = api.post("ai/photo", json=photo)
    assert res.status_code == 502 and "private caption" not in res.text
    monkeypatch.setattr(
        gateway,
        "generate",
        lambda *a, **kw: iter(['{"kind":"nutrition","name":"沙拉"}']),
    )
    assert api.post("ai/photo", json=photo | {"kind": "health"}).status_code == 422


FOOD = {"name": "米饭", "grams": 120.5, "confidence": "high"}


@pytest.mark.parametrize("kind", ["nutrition", "auto"])
def test_plate_is_preview_only(api, photo, monkeypatch, kind):
    foods = [FOOD, dict(FOOD, name="番茄炒蛋", grams=None, confidence="low")]

    def fake(messages, *_a, **_kw):
        assert "foods" in messages[0]["text"]
        yield dumps({"kind": "nutrition", "meal": "午餐", "foods": foods})

    monkeypatch.setattr(gateway, "generate", fake)
    assert api.get("ai/status").json()["photo_items"]
    result = api.post("ai/photo", json=photo | {"itemize": True, "kind": kind})
    assert result.status_code == 200
    item = result.json()
    assert item["foods"] == foods
    assert item["data"]["name"] == "米饭、番茄炒蛋"
    assert item["data"]["meal"] == "午餐"
    assert "amount" not in item["data"] and "protein" not in item["data"]
    assert "番茄炒蛋" not in dumps(api.get("ai/history").json(), ensure_ascii=False)


@pytest.mark.parametrize(
    "changes",
    [
        {"foods": []},
        {"foods": [FOOD] * 17},
        {"foods": [dict(FOOD, grams=0)]},
        {"foods": [dict(FOOD, grams=1.111)]},
        {"foods": [dict(FOOD, grams=10001)]},
        {"foods": [dict(FOOD, grams=True)]},
        {"foods": [dict(FOOD, grams="100")]},
        {"foods": [dict(FOOD, confidence="maybe")]},
        {"foods": [dict(FOOD, name="已保存")]},
        {"foods": [dict(FOOD, name=" ")]},
        {"foods": [dict(FOOD, protein=30)]},
        {"amount": 350},
        {"kind": "health"},
        {"meal": "明天"},
        {"label": True},
    ],
)
def test_bad_plate_rejected(api, photo, monkeypatch, changes):
    raw = dumps({"kind": "nutrition", "foods": [FOOD]} | changes)
    monkeypatch.setattr(gateway, "generate", lambda *a, **kw: iter([raw]))
    assert api.post("ai/photo", json=photo | {"itemize": True}).status_code == 422


def test_preserve_label_and_old_client(api, photo, monkeypatch):
    raw = {"kind": "nutrition", "label": True, "name": "饼干", "amount": 75}
    monkeypatch.setattr(gateway, "generate", lambda *a, **kw: iter([dumps(raw)]))
    result = api.post("ai/photo", json=photo | {"itemize": True})
    assert result.json()["data"]["amount"] == 75 and "foods" not in result.json()
    raw.update(foods=[FOOD])
    assert api.post("ai/photo", json=photo).status_code == 422
