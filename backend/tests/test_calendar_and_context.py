"""Calendar bounds, conversation scope and privacy on all model paths."""

import json
from datetime import date, datetime
from zoneinfo import ZoneInfo

import pytest
from conftest import LOGIN

from app.intelligence import gateway, workflow
from app.intelligence.skills import choose, safety_reply

DAY = date(2024, 3, 31)


@pytest.mark.parametrize(
    ("q", "start", "end", "compare"),
    [
        ("近 100 天的步数", "2023-12-23", "2024-03-31", None),
        ("最近366天卧推", "2023-04-01", "2024-03-31", None),
        ("过去三十天的饮食", "2024-03-02", "2024-03-31", None),
        ("近四周睡眠", "2024-03-04", "2024-03-31", None),
        ("近两周的 RPE", "2024-03-18", "2024-03-31", None),
        ("上个月的体重", "2024-02-01", "2024-02-29", None),
        ("本月和上月相比的热量", "2024-03-01", "2024-03-29", "2024-02-01"),
        ("2024-02-29 至 2024-03-01 饮食", "2024-02-29", "2024-03-01", None),
        ("2023-12-31 步数", "2023-12-31", "2023-12-31", None),
        ("那和上周比呢", "2024-03-25", "2024-03-31", "2024-03-18"),
    ],
)
def test_explicit_ranges_and_equal_calendar_comparisons(q, start, end, compare):
    plan = choose(q, "chat", DAY, previous={"skills": ["nutrition"]})
    assert (str(plan.window.start), str(plan.window.end)) == (start, end)
    assert (
        str(plan.window.compare_start) if plan.window.compare_start else None
    ) == compare
    assert plan.local


@pytest.fixture(autouse=True)
def isolate(monkeypatch):
    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            if isinstance(tz, ZoneInfo):
                return cls(
                    2024, 3, 31, 12, tzinfo=ZoneInfo("Asia/Shanghai")
                ).astimezone(tz)
            return datetime.now(tz)

    monkeypatch.setattr(workflow, "datetime", Clock)
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("fake", "", ""))
    monkeypatch.setattr(gateway, "embed", lambda c: [None] * len(c))
    prompts = []

    def generate(prompt, *a, **kw):
        prompts.append(prompt)
        yield '{"actions":["check_diary"]}' if kw.get("structured") else "请核对原文。"

    monkeypatch.setattr(gateway, "generate", generate)
    return prompts


def chat(api, text):
    response = api.post("ai/chat", json={"text": text})
    return json.loads(response.text.splitlines()[-2][6:])["result"]


@pytest.mark.parametrize(
    "phrase",
    [
        "最近0天",
        "过去367天",
        "近10000天",
        "近99周",
        "2024-02-30",
        "2024-04-01",
        "2024-02-03至2024-01-01",
        "2022-03-31到2024-03-31",
        "0001-01-01",
        "2024-01-01、2024-02-01、2024-03-01",
    ],
)
def test_invalid_requests_never_fall_back_to_last_week(api, isolate, phrase):
    r = chat(api, phrase + "饮食")
    assert r["tools"] == [] and "日期" in r["answer"]
    assert isolate == []


def test_follow_up_duration_and_week_to_date_comparison_stay_local(api, isolate):
    chat(api, "卧推训练量")
    before = len(isolate)
    for q in ("近三十天呢", "和上周比呢", "继续"):
        r = chat(api, q)
        assert r["follow_up"] and r["tools"] == ["strength_log"]
        assert r["focus"] == "卧推"
    assert r["comparison_start"] == "2024-03-18"
    assert len(isolate) == before


def test_session_id_reuse_cannot_link_after_logout(api):
    chat(api, "昨天体重")
    assert api.post("auth/logout").is_success
    tokens = api.post("auth/login", json=LOGIN).json()
    api.headers["Authorization"] = "Bearer " + tokens["access_token"]
    result = chat(api, "继续")
    assert result["follow_up"] is False
    assert not result["tools"]


def test_user_content_does_not_enter_metadata_or_stats_egress(api, isolate):
    assert api.post(
        "ai/knowledge",
        json={
            "title": "隐私标题",
            "source": "隐私地址",
            "content": "饮食笔记 隐私原文",
        },
    ).is_success
    r = chat(api, "分析饮食")
    assert "饮食" in isolate[-1]
    assert "隐私" not in isolate[-1]
    assert "隐私" not in api.get("ai/runs").text
    assert r["references"][0]["source"] == "隐私地址"
    assert r["references"][1]["pmid"] == 25372176


def test_generic_private_notes_require_explicit_reference_request(api, isolate):
    assert api.post(
        "ai/knowledge",
        json={"title": "私有", "source": "笔记", "content": "握距调整 私有片段"},
    ).is_success
    chat(api, "握距怎么调整")
    assert "私有片段" not in isolate[-1]
    chat(api, "请参考我的笔记，握距怎么调整")
    assert "私有片段" in isolate[-1]


@pytest.mark.parametrize(
    "text", ["我的疲劳分析", "健康分析", "最近睡眠和疲劳分析", "今天的日常恢复分享"]
)
def test_descriptive_words_are_not_requests_for_scores(text):
    assert safety_reply(text) is None


def test_followup_preserves_combined_personal_baseline_and_no_unrequested_values(
    api, isolate
):
    first = chat(api, "睡眠和体重对比个人基线")
    assert set(first["baseline_measures"]) == {"体重", "睡眠时长"}
    for text in ("再具体点", "上周呢"):
        result = chat(api, text)
        assert result["follow_up"]
        assert set(result["baseline_measures"]) == {"体重", "睡眠时长"}
        assert "静息心率" not in result["answer"]
    assert not isolate


@pytest.mark.parametrize(
    ("text", "start", "end"),
    [
        ("近三个月步数", "2024-01-01", "2024-03-31"),
        ("最近一个月睡眠", "2024-03-01", "2024-03-31"),
        ("过去12个月体重", "2023-04-01", "2024-03-31"),
        ("昨日跑步", "2024-03-30", "2024-03-30"),
        ("昨晚睡眠", "2024-03-30", "2024-03-30"),
        ("前晚睡了多久", "2024-03-29", "2024-03-29"),
    ],
)
def test_calendar_aliases_and_rolling_months(text, start, end):
    plan = choose(text, "chat", DAY)
    assert (str(plan.window.start), str(plan.window.end)) == (start, end)


def test_rolling_months_on_an_intermediate_day_and_followup(api, isolate):
    day = date(2026, 4, 10)
    plan = choose("最近3个月步数", "chat", day)
    assert plan.window.start == date(2026, 1, 11)
    assert plan.window.end == day
    chat(api, "上个月的睡眠")
    result = chat(api, "近两个月呢")
    assert result["follow_up"] and result["start"] == "2024-02-01"
    assert not isolate


@pytest.mark.parametrize(
    "phrase",
    [
        "近零个月",
        "近13个月",
        "过去999个月",
        "2024/02/03",
        "2024-2-4",
        "2024年4月1日",
        "下个月",
        "明天",
        "下周",
        "2024-01-03和2024-01-05",
    ],
)
def test_unavailable_dates_are_clarified_instead_of_querying_another_window(
    api, isolate, phrase
):
    result = chat(api, phrase + "的睡眠")
    assert result["skill"] == "clarify" and not result["tools"]
    assert not isolate
