"""Provider routing, privacy and response validation. No credentials or network."""

import json

import httpx
import pytest

from app.intelligence import gateway, photo


@pytest.fixture
def silicon(monkeypatch):
    monkeypatch.setenv("AI_API_KEY", "synthetic")
    monkeypatch.setenv("AI_BASE_URL", "https://api.siliconflow.cn/v1/")
    monkeypatch.setenv("AI_MODEL", "text")
    monkeypatch.setenv("AI_PHOTO_MODEL", "vision")
    monkeypatch.setattr(gateway, "find_spec", lambda _: None)
    calls = []

    def respond(request):
        assert str(request.url) == "https://api.siliconflow.cn/v1/chat/completions"
        assert request.headers["authorization"] == "Bearer synthetic"
        body = json.loads(request.content)
        calls.append(body)
        answer = (
            '```json\n{"kind":"health","amount":68.4,"measure":"体重"}\n```'
            if body["model"] == "vision"
            else "你好"
        )
        return httpx.Response(
            200,
            json={
                "choices": [{"message": {"content": answer}, "finish_reason": "stop"}],
                "usage": {"total_tokens": 23},
            },
        )

    client = httpx.Client
    monkeypatch.setattr(
        gateway.httpx,
        "Client",
        lambda **kw: client(transport=httpx.MockTransport(respond), **kw),
    )
    return calls


def test_text_and_image_stay_separate(silicon):
    assert gateway.enabled()
    usage = {}
    assert "".join(gateway.generate("问候", usage)) == "你好"
    assert usage["tokens"] == 23
    list(gateway.generate("抽取 JSON", {}, structured=True))
    request = photo.PhotoRequest(jpeg="abc", consent=True)
    draft = photo.draft(request, "abc", "2026-12-27", {})
    assert draft["data"]["measure"] == "体重" and draft["data"]["amount"] == 68.4
    assert [call["model"] for call in silicon] == ["text", "text", "vision"]
    assert "response_format" not in silicon[0] and "response_format" not in silicon[2]
    assert silicon[1]["response_format"] == {"type": "json_object"}
    assert "data:image" not in str(silicon[:2])
    assert "问候" not in str(silicon[2])
    assert "synthetic" not in str(silicon)


def test_missing_key_or_untrusted_host(silicon, monkeypatch):
    monkeypatch.setenv("AI_BASE_URL", "https://api.siliconflow.cn.example/v1")
    assert not gateway.enabled()
    monkeypatch.setenv("AI_BASE_URL", gateway.SILICONFLOW)
    monkeypatch.delenv("AI_API_KEY")
    assert not gateway.enabled()
    with pytest.raises(Exception) as err:
        list(gateway.generate("hello", {}))
    assert err.value.status_code == 503
    assert not silicon


def test_no_alternate_vision(silicon):
    with pytest.raises(ValueError):
        list(gateway.generate([], {}, alt=True))
    assert not silicon


@pytest.mark.parametrize(
    "raw",
    [
        '```json\n{"kind":"health","amount":68.4,"measure":"kg"}\n```',
        '建议\n```json\n{"kind":"nutrition","name":"苹果"}\n```',
        '{"kind":"health","measure":"体重","amount":60,"amount":80}',
    ],
)
def test_invalid_photo_fails_closed(raw, monkeypatch):
    monkeypatch.setattr(photo, "generate_text", lambda *_a, **_kw: iter([raw]))
    req = photo.PhotoRequest(jpeg="abc", consent=True)
    with pytest.raises(ValueError):
        photo.draft(req, "abc", "2026-12-27", {})
