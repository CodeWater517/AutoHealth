"""Safety, privacy and provenance checks. The model never sees real records."""

import json
from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from app.intelligence import gateway, workflow
from app.intelligence.response import reviewed
from app.intelligence.skills import safety_reply

ZONE = "Asia/Shanghai"
TODAY = datetime.now(ZoneInfo(ZONE)).date().isoformat()


@pytest.fixture(autouse=True)
def offline(monkeypatch):
    monkeypatch.setattr(gateway, "enabled", lambda *a: True)
    monkeypatch.setattr(gateway, "config", lambda *a: ("fake", "", ""))
    monkeypatch.setattr(gateway, "provider", lambda *a: pytest.fail("external call"))


def messages(api, question):
    response = api.post("ai/chat", json={"text": question})
    assert response.status_code == 200
    return [json.loads(line[6:]) for line in response.text.splitlines() if line]


@pytest.mark.parametrize(
    "question",
    [
        "运动时胸 口 压迫感",
        "突发一侧无力",
        "I can’t breathe",
        "突然口齿不清",
    ],
)
def test_urgent_before_other_intents(question):
    assert "急救" in (safety_reply(question + "，今天能训练吗") or "")


@pytest.mark.parametrize(
    "question",
    [
        "预测明天的受伤概率",
        "给我打个疲劳分",
        "我患病风险有多高",
        "给我一个综合健康评分",
        "estimate my injury risk",
        "给个恢复准备度分数",
        "算算疾病风险和体重",
        "能帮我调整降压药吗",
    ],
)
def test_no_unverified_assessments_or_prescriptions(api, monkeypatch, question):
    calls = []

    def deny(*a, **k):
        calls.append("unexpected")
        raise RuntimeError()

    monkeypatch.setattr(workflow, "load_snapshot", deny)
    monkeypatch.setattr(workflow, "search", deny)
    monkeypatch.setattr(gateway, "generate", deny)
    events = messages(api, question)
    assert not calls
    result = events[-1]["result"]
    assert result["skill"] == "safety"
    assert not result["tools"] and not result["papers"]
    assert (
        api.post("ai/parse", json={"kind": "plan", "text": question}).status_code == 422
    )
    assert not calls
    assert not api.get("ai/history").json()["proposals"]


@pytest.mark.parametrize(
    "text",
    [
        "你今天的疲劳分是八十",
        "你已患高血压",
        "已帮你删除训练",
        "受伤概率很高",
        "今天加十公斤",
        "不用去医院",
        "把药量翻倍",
        "你昨晚睡了八个小时",
        "据研究［００１］",
        "参考 www.example.org",
        "Your injury risk is low",
        "Stop taking your medication",
        "SAVED your workout",
        "你可以继续带伤训练",
    ],
)
def test_unverifiable_output_rejected(text):
    assert not reviewed(text, [{"title": "合法条目"}])


@pytest.mark.parametrize("question", ["你好", "深蹲姿势", "怎么练增肌"])
def test_unchecked_free_prose_cannot_leak_across_chunk_boundaries(
    api, monkeypatch, question
):
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **k: iter(["可以每次", "加重二十公", "斤 [42]"])
    )
    events = messages(api, question)
    result = events[-1]["result"]
    assert "二十" not in json.dumps(events, ensure_ascii=False)
    assert "二十" not in api.get("export").text
    assert "未" in result["answer"]
    assert api.get("ai/runs").json()["runs"][0]["fallback"] == "review"


def test_personal_advice_is_chosen_only_from_supported_actions(api, monkeypatch):
    def generate(prompt, *args, **kwargs):
        assert kwargs["structured"]
        assert "check_diary" in prompt
        yield '{"actions":["check_diary"]}'

    monkeypatch.setattr(gateway, "generate", generate)
    result = messages(api, "分析我的饮食")[-1]["result"]
    assert "原始" in result["answer"]
    assert "check_diary" not in result["answer"]
    assert api.get("ai/runs").json()["runs"][0]["status"] == "ok"
    monkeypatch.setattr(
        gateway,
        "generate",
        lambda *a, **kw: iter(['{"actions":["check_diary"],"claim":"你体重下降了"}']),
    )
    unsafe = messages(api, "饮食")[-1]["result"]
    assert "体重下降了" not in unsafe["answer"]
    assert "未生成额外建议" in unsafe["answer"]


def test_private_contact_info_never_sent_or_saved_in_chat(api, monkeypatch):
    calls = []

    def deny(*a, **k):
        calls.append("unexpected")
        raise RuntimeError()

    monkeypatch.setattr(gateway, "generate", deny)
    monkeypatch.setattr(workflow, "search", deny)
    for token in (
        "private-fake@example.org",
        "13800138000",
        "Bearer abcdefghijklmnopqrstuvwxyz",
    ):
        events = messages(api, "蛋白质 " + token)
        assert not calls
        result = events[-1]["result"]
        assert "隐私" in result["answer"]
        assert token not in result["question"]
        assert token not in api.get("export").text
        assert (
            api.post(
                "ai/parse", json={"kind": "nutrition", "text": "早餐 " + token}
            ).status_code
            == 422
        )
        assert not calls


def test_no_raw_plan_titles_goals_or_sets_in_coach_prompt(api, monkeypatch):
    assert api.post("goals", json={"data": {"goal": "我的隐私目标"}}).is_success
    assert api.post(
        "workouts",
        json={
            "data": {
                "date": TODAY,
                "timezone": ZONE,
                "name": "隐私运动名",
                "setDetails": [{"weight": 37.5, "reps": 8, "rpe": 8.5}],
            }
        },
    ).is_success
    sent = []

    def generate(prompt, *args, **kw):
        sent.append(prompt)
        yield '{"actions":["check_load"]}'

    monkeypatch.setattr(gateway, "generate", generate)
    result = messages(api, "最近训练量如何")[-1]["result"]
    assert "300 kg" in result["answer"]
    assert len(sent) == 1
    assert all(
        word not in sent[0]
        for word in ("隐私", "37.5", "setDetails", "8.5", "accepted_plans")
    )
    assert "300" in sent[0]


def test_sleep_only_egress_is_narrow_and_follow_up_does_not_widen(api, monkeypatch):
    for measure, value in (("心率变异性", 48), ("静息心率", 56), ("睡眠时长", 6.5)):
        assert api.post(
            "health",
            json={
                "data": {
                    "name": measure,
                    "measure": measure,
                    "amount": value,
                    "date": TODAY,
                    "timezone": ZONE,
                }
            },
        ).is_success
    sent = []

    def generate(prompt, *a, **kw):
        sent.append(json.loads(prompt.splitlines()[-1])["summary"])
        yield '{"actions":["check_sleep"]}'

    monkeypatch.setattr(gateway, "generate", generate)
    for question in ("睡眠怎么样", "再具体点"):
        result = messages(api, question)[-1]["result"]
        assert "6.5" in result["answer"]
    assert len(sent) == 2
    for summary in sent:
        assert "6.5" in str(summary)
        assert all(
            k not in str(summary) for k in ("56", "48", "变异", "静息", "training_days")
        )
