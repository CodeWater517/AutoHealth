"""Synthetic local data only. Fail immediately on any real provider call."""

import json
import re
from datetime import UTC, date, datetime, timedelta
from uuid import uuid4

import pytest
from conftest import LOGIN
from sqlalchemy import select
from sqlalchemy.orm import Session

from app import intelligence
from app.intelligence import gateway, workflow
from app.intelligence.evidence import PAPERS
from app.intelligence.models import Item
from app.intelligence.skills import SKILLS, choose
from app.intelligence.tools import TOOLS

TODAY = date(2026, 4, 10)  # Friday
ZONE = "Asia/Shanghai"


@pytest.fixture(autouse=True)
def isolated(monkeypatch):
    class Clock(datetime):
        @classmethod
        def now(cls, tz=None):
            if tz == UTC:
                return datetime.now(UTC)  # session TTL uses the real Item.created clock
            return cls.fromisoformat("2026-04-10T00:30:00+08:00").astimezone(tz)

    monkeypatch.setattr(intelligence, "datetime", Clock)
    monkeypatch.setattr(workflow, "datetime", Clock)
    for prefix in ("AI_", "AI_ALT_"):
        monkeypatch.setenv(prefix + "MODEL", "fake")
        monkeypatch.setenv(prefix + "API_KEY", "test-only-key")
        monkeypatch.delenv(prefix + "BASE_URL", raising=False)
    monkeypatch.delenv("AI_EMBED_MODEL", raising=False)
    monkeypatch.setattr(gateway, "find_spec", lambda _: True)
    monkeypatch.setattr(gateway, "provider", lambda *a: pytest.fail("External call"))


@pytest.fixture
def prompts(monkeypatch):
    calls = []

    def generate(prompt, *a, **kwargs):
        calls.append(prompt)
        yield "请保持一致的记录条件。"

    monkeypatch.setattr(gateway, "generate", generate)
    return calls


def add(api, collection, name, days=0, **fields):
    data = dict(
        name=name, date=str(TODAY - timedelta(days=days)), timezone=ZONE, **fields
    )
    if collection == "health":
        data["measure"] = name
    response = api.post(collection, json={"data": data})
    assert response.status_code == 200, response.text
    return response.json()


def analyze(api, text, **options):
    response = api.post("ai/analysis", json=dict(text=text, **options))
    assert response.status_code == 200, response.text
    return response.json()


def chat(api, text, **options):
    response = api.post("ai/chat", json=dict(text=text, **options))
    assert response.status_code == 200, response.text
    chunks = [
        json.loads(line[6:])
        for line in response.text.splitlines()
        if line.startswith("data: ")
    ]
    assert "result" in chunks[-1], chunks
    result = chunks[-1]["result"]
    assert "".join(chunk["delta"] for chunk in chunks[:-1]) == result["answer"]
    return result


def test_catalogue():
    assert {t for skill in SKILLS.values() for t in skill.tools} == set(TOOLS)
    assert len({p.doi for p in PAPERS.values()}) == len(PAPERS)
    for p in PAPERS.values():
        assert p.page >= 1 and p.scope and re.fullmatch(r"10\.[0-9]+/\S+", p.doi)


@pytest.mark.parametrize(
    ("text", "tools"),
    [
        ("你好", ()),
        ("深蹲动作和握距", ()),
        ("训练量和蛋白质、睡眠", ("food_diary", "recovery_signals", "strength_log")),
        ("我想比较 HRV 和有氧时长", ("recovery_signals", "timed_activity")),
        ("卧推加重量有没有进步", ("strength_log",)),
        ("本周走了多少步", ("daily_steps",)),
        ("我的体脂率", ("body_fat_log",)),
        ("体重指数", ("body_mass_index",)),
    ],
)
def test_skills_select_only_required_tools(text, tools):
    assert choose(text, "chat", TODAY).tools == tools


def test_local_api_works_without_ai_and_does_not_write(client, api, monkeypatch):
    monkeypatch.delenv("AI_MODEL")
    monkeypatch.setattr(workflow, "search", lambda *a, **k: pytest.fail("retrieval"))
    before = api.get("export").json()["intelligence"]
    result = analyze(api, "最近蛋白质和恢复情况")
    assert result["metrics"]["food_diary"]["nutrition"]["protein_g"] is None
    assert result["metrics"]["recovery_signals"]["睡眠时长"]["days"] == 0
    assert api.get("export").json()["intelligence"] == before
    client.headers.pop("Authorization")
    assert client.post("ai/analysis", json={"text": "体重"}).status_code == 401


def test_nutrition_independent_coverage_zero_and_missing(api):
    add(api, "nutrition", "早", amount=230, protein=0)
    add(api, "nutrition", "晚", protein=50, fat=20)
    add(api, "nutrition", "加餐", 6, fat=0, amount=300)
    add(api, "nutrition", "外部", 7, protein=100)
    add(api, "nutrition", "未来", -1, protein=400)
    result = analyze(api, "蛋白和热量")
    metrics = result["metrics"]["food_diary"]
    assert metrics["nutrition"] == {
        "kcal": 530,
        "protein_g": 50,
        "carbs_g": None,
        "fat_g": 20,
    }
    assert metrics["nutrition_daily_mean"] == {
        "kcal": 265,
        "protein_g": 50,
        "carbs_g": None,
        "fat_g": 10,
    }
    assert metrics["coverage"]["protein_g"] == {"days": 1, "missing_entries": 1}
    assert metrics["coverage"]["carbs_g"]["days"] == 0
    assert result["papers"] == ["diary"] and "[1]" in result["answer"]


def test_same_day_protein_matching_never_leaves_server(api, monkeypatch):
    monkeypatch.setattr(workflow, "search", lambda *a, **k: pytest.fail("embedding"))
    add(api, "health", "体重", amount=60, measuredTime="06:00")
    add(api, "health", "体重", amount=70, measuredTime="08:00")
    add(api, "health", "体重", amount=90)
    add(api, "nutrition", "餐一", protein=100)
    add(api, "nutrition", "餐二", protein=40)
    add(api, "health", "体重", 1, amount=80)
    add(api, "nutrition", "餐三", 1, protein=80)
    add(api, "nutrition", "缺称重", 2, protein=300)
    question = "按体重算我每公斤的蛋白质"
    report = analyze(api, question)
    assert report["metrics"]["protein_per_kg"] == {
        "matched_days": 2,
        "mean_g_per_kg_day": 1.5,
    }
    result = chat(api, question)
    assert result["answer"] == report["answer"]
    assert "1.5 克/千克/天" in result["answer"]
    assert "protein" in result["papers"]
    assert api.get("ai/runs").json()["runs"][0]["model"] == "local"


def test_body_and_steps_compatible_with_analytics(api):
    profile = {
        "name": "机密姓名",
        "birthday": "",
        "gender": "",
        "work_activity": "",
        "height_cm": "175",
    }
    assert api.put("profile", json={"data": profile, "base_version": 0}).is_success
    add(api, "health", "体重", amount=70)
    add(api, "health", "体重", 1, amount=72)
    add(api, "health", "体重", 7, amount=75)
    add(api, "health", "体重", 13, amount=77)
    add(api, "health", "体重", 14, amount=99)
    add(api, "health", "步数", amount=200, measuredTime="09:00")
    add(api, "health", "步数", amount=8000, measuredTime="21:00")
    add(api, "health", "步数", 1, amount=0)
    add(api, "health", "体脂率", amount=20.5)
    metrics = analyze(api, "BMI、体重、步数和体脂")["metrics"]
    expected = api.get(f"analytics?end={TODAY}").json()
    weight = metrics["weight_trend"]
    assert weight["mean_kg"] == expected["weight_mean_7d_kg"] == 71
    assert weight["change_percent"] == pytest.approx(expected["weight_change_percent"])
    assert weight["delta_kg"] == -5 and weight["previous_days"] == 2
    assert metrics["body_mass_index"]["bmi"] == pytest.approx(70 / 1.75**2)
    assert metrics["daily_steps"] == {"days": 2, "total": 8000, "mean": 4000}
    assert metrics["body_fat_log"]["mean_percent"] == 20.5
    assert "机密姓名" not in chat(api, "BMI")["answer"]


def test_no_imputation_or_extrapolation(api):
    add(api, "health", "体重", amount=65)
    add(api, "nutrition", "昨天", 1, protein=120)
    metrics = analyze(api, "BMI 和体脂、步数、体重、每公斤蛋白质")["metrics"]
    assert metrics["body_mass_index"]["bmi"] is None
    assert metrics["body_fat_log"]["mean_percent"] is None
    assert metrics["daily_steps"]["total"] is None
    assert metrics["weight_trend"]["change_percent"] is None
    assert metrics["protein_per_kg"]["mean_g_per_kg_day"] is None


def test_recovery_uses_last_daily_values_and_reference_scope(api):
    for hours, time in [(6, "06:00"), (7, "09:00"), (8, None)]:
        add(api, "health", "睡眠时长", amount=hours, measuredTime=time)
    add(api, "health", "睡眠时长", 2, amount=6.5)
    add(api, "health", "心率变异性", amount=40)
    add(api, "health", "心率", amount=88)
    add(api, "health", "静息心率", 7, amount=55)
    report = analyze(api, "恢复情况")
    signals = report["metrics"]["recovery_signals"]
    assert signals["睡眠时长"] == {
        "mean": 6.75,
        "days": 2,
        "days_below_7h": 1,
        "unit": "小时",
    }
    assert signals["静息心率"]["mean"] is None
    assert "心率" not in signals
    assert report["papers"] == ["sleep", "heart"]
    assert "18–60" in report["answer"]


def test_strength_matches_by_name_only_and_respects_unknown_loads(api):
    add(
        api,
        "workouts",
        "卧推",
        setDetails=[{"weight": 50, "reps": 5}, {"weight": 60, "reps": 5}],
        duration=30,
    )
    add(api, "workouts", "卧推", 7, amount=50, sets=2, reps=5)
    add(api, "workouts", "深蹲", amount=80, sets=3, reps=5)
    add(api, "workouts", "深蹲", 8, sets=2, reps=5)
    add(api, "workouts", "引体", 7, sets=3, reps=6, amount=0)
    add(api, "workouts", "引体", sets=3, reps=6, amount=5)
    add(api, "workouts", "跑步", duration=35, distance=5)
    result = analyze(api, "力量进步和有氧情况")["metrics"]
    lifts = result["strength_log"]["exercises"]
    assert lifts["卧推"]["change_percent"] == 10
    assert lifts["深蹲"]["delta_kg"] is None
    assert lifts["引体"]["change_percent"] is None and lifts["引体"]["delta_kg"] == 90
    assert result["timed_activity"] == {
        "days": 1,
        "minutes": 35,
        "distance_km": 5,
        "intensity_known": False,
    }
    assert set(
        analyze(api, "卧推有进步吗")["metrics"]["strength_log"]["exercises"]
    ) == {"卧推"}


def test_local_calendar_and_excluded_tombstones(api):
    row = add(api, "nutrition", "待删", 1, amount=200)
    assert api.delete(
        "nutrition/" + row["id"] + "?base_version=1&op_id=" + str(uuid4())
    ).is_success
    add(api, "nutrition", "未删", 1, amount=10)
    add(api, "nutrition", "今天", amount=50)
    result = analyze(api, "今天的热量", timezone="America/New_York")
    assert result["start"] == result["end"] == "2026-04-09"
    assert result["metrics"]["food_diary"]["nutrition"]["kcal"] == 10
    last = analyze(api, "上周的饮食")
    assert (last["start"], last["end"]) == ("2026-03-30", "2026-04-05")
    assert analyze(api, "这周饮食")["start"] == "2026-04-06"
    assert analyze(api, "本周周报", mode="weekly")["start"] == "2026-04-04"


def test_follow_up_reads_fresh_records_without_replaying_history(api, prompts):
    add(api, "nutrition", "早餐", protein=40)
    first = chat(api, "最近的蛋白质呢，隐私问题")
    add(api, "nutrition", "晚餐", protein=30)
    second = chat(api, "再具体点")
    assert not first["follow_up"] and second["follow_up"]
    assert second["skills"] == ["nutrition"] and "70 克" in second["answer"]
    assert "隐私问题" not in prompts[-1] and first["answer"] not in prompts[-1]
    assert "请保持一致" not in prompts[-1]
    other = chat(api, "那睡眠呢")
    assert not other["follow_up"] and other["skills"] == ["recovery"]
    assert '"nutrition"' not in prompts[-1]


def test_follow_up_is_scoped_to_login_provider_and_time(api, prompts, engine):
    chat(api, "饮食")
    assert not chat(api, "展开说说", alt=True)["follow_up"]
    chat(api, "回顾本周", mode="weekly")
    assert chat(api, "继续")["skills"] == ["nutrition"]
    with Session(engine) as db:
        for turn in db.scalars(select(Item).filter_by(category="chat")):
            turn.created = datetime.now(UTC) - timedelta(minutes=31)
        db.commit()
    assert not chat(api, "继续")["follow_up"]
    chat(api, "饮食")
    tokens = api.post("auth/login", json=LOGIN).json()
    api.headers["Authorization"] = "Bearer " + tokens["access_token"]
    assert not chat(api, "继续")["follow_up"]


def test_narrow_exercise_follow_up(api, prompts):
    add(api, "workouts", "卧推", sets=3, reps=10, amount=50)
    add(api, "workouts", "深蹲", sets=3, reps=10, amount=100)
    first = chat(api, "卧推有进步吗")
    assert first["focus"] == "卧推"
    second = chat(api, "这个动作呢")
    assert second["focus"] == "卧推"
    assert "深蹲" not in prompts[-1] and "深蹲" not in second["answer"]


def test_weekly_and_general_minimize_remote_data(api, prompts):
    assert api.post("goals", json={"data": {"goal": "目标隐私"}}).is_success
    add(api, "health", "体重", amount=67.65)
    add(api, "health", "睡眠时长", amount=6.25)
    add(api, "health", "心率变异性", amount=30)
    add(api, "workouts", "动作隐私", sets=3, reps=8, amount=50, notes="训练备注")
    add(api, "nutrition", "食物隐私", protein=18, notes="饮食备注")
    first = chat(api, "你好")
    assert first["skills"] == ["general"]
    assert json.loads(prompts[-1].split("\n")[-1])["summary"] == {}
    report = chat(api, "本周训练、营养和恢复周报", mode="weekly")
    assert report["tools"] == [
        "strength_log",
        "timed_activity",
        "food_diary",
        "recovery_signals",
    ]
    prompt = prompts[-1]
    assert all(
        t not in prompt for t in ("67.65", "目标隐私", "动作隐私", "食物隐私", "备注")
    )
    assert "6.25" in prompt and "protein_g" in prompt
    assert "动作隐私" in report["answer"] and "18 克" in report["answer"]
    assert api.get("ai/history").json()["history"][-1]["answer"] == report["answer"]
    runs = api.get("ai/runs")
    assert "动作隐私" not in runs.text and "6.25" not in runs.text


def test_trusted_citations_after_private_notes(api, prompts):
    assert api.post(
        "ai/knowledge",
        json={"title": "自有笔记", "source": "notes", "content": "饮食记录方法"},
    ).is_success
    result = chat(api, "饮食")
    assert result["references"][0]["source"] == "notes"
    assert result["references"][1] == PAPERS["diary"].reference()
    assert "[2]" in result["answer"] and "[2]" in prompts[-1]
    assert api.get("ai/runs").json()["runs"][0]["papers"] == ["diary"]


@pytest.mark.parametrize(
    "unsafe", ["虚构资料 [999]", "请加重 300 kg", "已为你保存", "确诊为某病", ""]
)
def test_rejected_supplement_not_streamed_or_saved(api, monkeypatch, unsafe):
    monkeypatch.setattr(gateway, "generate", lambda *a, **kw: iter([unsafe]))
    result = chat(api, "饮食")
    assert result["answer"].endswith("补一餐的份量和营养信息。[1]")
    if unsafe:
        assert unsafe not in result["answer"] and unsafe not in api.get("export").text
    assert api.get("ai/runs").json()["runs"][0]["fallback"] == "review"


def test_provider_failure_keeps_verified_facts_only(api, monkeypatch):
    def broken(*a, **k):
        yield "坏的半句话"
        raise RuntimeError("secret-provider-error")

    monkeypatch.setattr(gateway, "generate", broken)
    add(api, "nutrition", "鸡蛋", protein=10)
    result = chat(api, "饮食")
    assert "10 克" in result["answer"] and result["answer"].endswith("[1]")
    assert "坏的半句话" not in api.get("export").text
    assert "secret-provider-error" not in api.get("export").text
    assert api.get("ai/runs").json()["runs"][0]["status"] == "fallback"


@pytest.mark.parametrize(
    "question",
    ["运动时胸口疼，能加重量吗", "呼吸困难如何恢复", "跑步时晕倒", "chest pain"],
)
def test_safety_precedes_routing_retrieval_and_plan(api, monkeypatch, question):
    def reject(*a, **k):
        pytest.fail("Accessed unneeded data or provider")

    monkeypatch.setattr(workflow, "load_snapshot", reject)
    monkeypatch.setattr(workflow, "search", reject)
    result = chat(api, question)
    assert result["skills"] == ["safety"] and "急救" in result["answer"]
    assert result["references"] == [] and result["tools"] == []
    assert (
        api.post("ai/parse", json={"text": question, "kind": "plan"}).status_code == 422
    )
    assert api.get("ai/history").json()["proposals"] == []


def test_plan_reuses_only_observed_loads_and_remains_pending(api, monkeypatch):
    add(api, "workouts", "深蹲", sets=3, reps=10, amount=60)
    payload = {
        "title": "草案",
        "goal": "练习",
        "exercises": [
            {"name": "深蹲", "sets": 3, "reps": 8, "weight": 60},
            {"name": "卧推", "sets": 2, "reps": 10, "weight": 60},
            {"name": "深蹲", "sets": 2, "reps": 10, "weight": 120},
        ],
    }
    monkeypatch.setattr(
        gateway, "generate", lambda *a, **kw: iter([json.dumps(payload)])
    )
    response = api.post("ai/parse", json={"kind": "plan", "text": "请做训练计划"})
    assert response.status_code == 200, response.text
    draft = response.json()
    assert draft["status"] == "pending" and draft["references"] == [
        PAPERS["resistance"].reference()
    ]
    assert [item.get("weight") for item in draft["data"]["exercises"]] == [
        60,
        None,
        None,
    ]
    assert api.get("plans").json() == []


def test_specific_follow_ups_keep_window_and_reset_on_topic_change(api, prompts):
    add(api, "nutrition", "蛋白来源", 1, protein=90)
    add(api, "nutrition", "今天", protein=80)
    add(api, "health", "体重", 1, amount=60)
    first = chat(api, "昨天蛋白质呢")
    assert first["start"] == "2026-04-09"
    detail = chat(api, "再详细一点")
    assert detail["follow_up"] and detail["start"] == first["start"]
    assert "90 克" in detail["answer"] and "80 克" not in detail["answer"]
    by_weight = chat(api, "按每公斤算呢？")
    assert by_weight["follow_up"] and "1.5 克/千克/天" in by_weight["answer"]
    assert len(prompts) == 2
    assert not chat(api, "今天的天气怎么样")["follow_up"]
    assert json.loads(prompts[-1].split("\n")[-1])["summary"] == {}


def test_day_range_stays_local_and_does_not_leak_to_follow_up(api, prompts):
    add(api, "nutrition", "较早", 28, protein=135)
    result = chat(api, "最近 30 天的蛋白质")
    assert "135 克" in result["answer"] and result["start"] == "2026-03-12"
    assert chat(api, "具体一点")["start"] == result["start"]
    assert not prompts


def test_missing_named_lift_does_not_substitute_another_exercise(api, prompts):
    add(api, "workouts", "深蹲", sets=5, reps=5, amount=110)
    first = chat(api, "卧推有进步吗")
    assert "本期没有" in first["answer"] and "深蹲" not in first["answer"]
    assert "深蹲" not in prompts[-1]
    add(api, "workouts", "卧推", sets=3, reps=8, amount=30)
    second = chat(api, "那下次能加重吗")
    assert second["follow_up"] and second["focus"] == "卧推"
    assert "720 kg" in second["answer"] and "深蹲" not in prompts[-1]


def test_weekly_with_explicit_weight_and_safety_follow_up_stay_local(api, prompts):
    result = chat(api, "本周训练与体重周报", mode="weekly")
    assert "weight_trend" in result["tools"]
    chat(api, "跑步时胸口一直很疼")
    follow = chat(api, "那可以继续练吗")
    assert follow["follow_up"] and follow["skill"] == "safety"
    assert not prompts


def test_postgres_retrieval_keeps_keyword_results_when_embedding_fails(
    api, engine, monkeypatch, prompts
):
    if engine.dialect.name != "postgresql":
        pytest.skip("PostgreSQL vector search only")
    assert api.post(
        "ai/knowledge",
        json={"title": "饮食笔记", "source": "test", "content": "饮食记录"},
    ).is_success

    def fail(*args, **kwargs):
        raise RuntimeError("unavailable-secret")

    monkeypatch.setattr(gateway, "embed", fail)
    result = chat(api, "饮食")
    assert result["references"][0]["source"] == "test"
    assert "unavailable-secret" not in api.get("export").text


@pytest.mark.parametrize(
    ("text", "skills"),
    [
        ("给我一份饮食计划", ("nutrition",)),
        ("我训练后吃什么", ("nutrition",)),
        ("跑步有进步吗", ("activity",)),
        ("帮我拟定睡眠计划", ("recovery",)),
        ("力量和有氧有进步吗", ("activity", "progression")),
    ],
)
def test_avoid_unnecessary_training_details(text, skills):
    assert choose(text, "chat", TODAY).skills == skills


def test_compare_same_weekdays_and_skip_weekend_gap(api, prompts):
    for ago, kg, sleep, protein in [(0, 60, 7, 70), (5, 120, 3, 10), (7, 50, 6, 65)]:
        add(api, "workouts", "卧推", ago, amount=kg, reps=5, sets=2)
        add(api, "health", "睡眠时长", ago, amount=sleep)
        add(api, "nutrition", "分餐", ago, protein=protein)
    question = "这周和上周相比，睡眠、蛋白质和卧推有进步吗"
    report = analyze(api, question)
    assert (report["start"], report["end"]) == ("2026-04-06", "2026-04-10")
    assert (report["comparison_start"], report["comparison_end"]) == (
        "2026-03-30",
        "2026-04-03",
    )
    stats = report["metrics"]
    assert stats["strength_log"]["exercises"]["卧推"]["change_percent"] == 20
    assert stats["food_diary"]["previous"]["nutrition"]["protein_g"] == 65
    assert stats["recovery_signals"]["previous"]["睡眠时长"]["mean"] == 6
    result = chat(api, question)
    assert "2026-03-30 至 2026-04-03" in result["answer"]
    assert "65 克" in result["answer"]
    assert not prompts


def test_today_vs_yesterday_uses_correct_direction_and_preserves_zero(api):
    add(api, "health", "步数", amount=9000)
    add(api, "health", "步数", 1, amount=0)
    add(api, "health", "体重", amount=70)
    add(api, "health", "体重", 1, amount=71)
    stats = analyze(api, "今天和昨天的步数和体重对比")["metrics"]
    assert stats["daily_steps"]["mean"] == 9000
    assert stats["daily_steps"]["previous"]["mean"] == 0
    assert stats["weight_trend"]["delta_kg"] == -1


def test_multiple_lift_names_bound_training_history_and_follow_ups(api, prompts):
    for name in ("卧推", "深蹲", "第三个私有动作"):
        add(api, "workouts", name, sets=1, reps=8, amount=55)
    for text in ("比较卧推和深蹲的进步", "再具体一点"):
        result = chat(api, text)
        assert "卧推" in result["answer"] and "深蹲" in result["answer"]
        assert (
            "第三个私有动作" not in result["answer"]
            and "第三个私有动作" not in prompts[-1]
        )
        assert json.loads(prompts[-1].split("\n")[-1])["summary"]["volume_kg"] == 880
