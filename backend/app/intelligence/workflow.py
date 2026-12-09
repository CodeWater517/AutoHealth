from datetime import datetime, timedelta
from typing import TypedDict

from sqlalchemy import select

from ..analytics import summarize
from ..models import Record
from ..schemas import zone
from .knowledge import search
from .models import Item

# Each skill has a narrow data scope. Only these aggregate fields may leave the server.
SKILLS = {
    "nutrition": (
        ("饮食", "蛋白", "营养", "食物", "吃"),
        "关注已记录部分，标明营养估算不确定性。",
        ("nutrition",),
    ),
    "recovery": (
        ("睡眠", "恢复", "疲劳", "心率"),
        "只讨论恢复趋势和数据缺口，避免诊断。",
        ("training_days", "duration_seconds", "daily_health"),
    ),
    "progression": (
        ("进步", "加重", "停滞", "负荷"),
        "比较同一动作在不同日期的完成情况，避免跨动作推断。",
        ("training_days", "volume_kg"),
    ),
    "exercise": (
        ("动作", "姿势", "握距", "技术"),
        "解释动作要点和可替代动作，避免给伤病下结论。",
        (),
    ),
    "hypertrophy": (
        (),
        "结合训练频率和目标，提出可以跟踪的建议。",
        ("training_days", "volume_kg", "duration_seconds"),
    ),
}


class State(TypedDict, total=False):
    question: str
    skill: str
    instruction: str
    context: dict
    evidence: list


def context_for(db, user, request):
    today = datetime.now(zone(request.timezone)).date()

    def choose(state):
        key = next(
            (
                k
                for k, (terms, _, _) in SKILLS.items()
                if any(w in state["question"] for w in terms)
            ),
            "hypertrophy",
        )
        return {"skill": key, "instruction": SKILLS[key][1]}

    def collect(state):
        summary = summarize(db, user, today, 7)
        keys = SKILLS[state["skill"]][2]
        if request.mode == "weekly":
            keys = (
                "training_days",
                "volume_kg",
                "duration_seconds",
                "nutrition",
                "daily_health",
            )
        context = {k: summary[k] for k in keys}
        if "daily_health" in context:
            context["daily_health"] = {
                day: {
                    k: v
                    for k, v in values.items()
                    if k in ("睡眠时长", "心率变异性", "静息心率")
                }
                for day, values in context["daily_health"].items()
            }
        if state["skill"] in ("hypertrophy", "progression"):
            goal = db.scalar(
                select(Record).filter_by(user_id=user.id, kind="goal", deleted=False)
            )
            if goal:
                context["goal"] = goal.data["goal"][:120]
            context["workouts"] = [
                {
                    k: row.data.get(k)
                    for k in (
                        "date",
                        "name",
                        "amount",
                        "reps",
                        "sets",
                        "setDetails",
                        "duration",
                    )
                }
                for row in db.scalars(
                    select(Record)
                    .filter_by(user_id=user.id, kind="workout", deleted=False)
                    .where(Record.local_date.between(today - timedelta(days=13), today))
                    .order_by(Record.local_date.desc())
                    .limit(20)
                )
            ]
            for row in context["workouts"]:
                row["setDetails"] = (row["setDetails"] or [])[:12]
            context["accepted_plans"] = [
                r.content["data"]["title"]
                for r in db.scalars(
                    select(Item)
                    .filter_by(user_id=user.id, category="intervention")
                    .order_by(Item.created.desc())
                    .limit(3)
                )
            ]
        return {"context": context}

    def retrieve(state):
        return {
            "evidence": search(
                db, user.id, state["question"], use_embedding=not request.alt
            )
        }

    initial = State(question=request.text)
    try:
        from langgraph.graph import END, START, StateGraph
    except ImportError:
        for step in (choose, collect, retrieve):
            initial.update(step(initial))
        return initial
    graph = StateGraph(State)
    graph.add_node("choose", choose)
    graph.add_node("collect", collect)
    graph.add_node("retrieve", retrieve)
    graph.add_edge(START, "choose")
    graph.add_edge("choose", "collect")
    graph.add_edge("collect", "retrieve")
    graph.add_edge("retrieve", END)
    return graph.compile().invoke(initial)
