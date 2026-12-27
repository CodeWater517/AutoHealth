"""Local plan drafting and review. Neither agent can commit a health mutation."""

import re
from collections import defaultdict
from dataclasses import dataclass
from datetime import date, timedelta
from itertools import groupby

from sqlalchemy import select

from ..analytics import total, volume
from ..models import Record
from .evidence import METHODS
from .models import Item
from .observations import Finding, display_label
from .skills import named_movements

ACTIONS = {
    "pause_and_consult": "你反馈了不适，请先暂停相关训练并咨询专业人员。",
    "discuss_barriers": "你反馈执行有困难，请先核对哪些动作或时间安排需要调整。",
    "verify_log": "请核对未见同名记录的动作是否改名、漏记或暂未练习。",
    "ask_feedback": "回顾这次练习的感受，确认难度和时间安排是否合适。",
    "compare_next_week": "下一次回顾时对照同名动作与主观感受，再决定是否需要调整。",
    "review_goals": "你反馈较轻松，可以先复核目标和动作质量，不自动加重。",
    "inactive": "原计划已更新、归档或删除，以下数据只用于回顾采纳时的版本。",
}
FEEDBACK_ACTIONS = {
    "discomfort": "pause_and_consult",
    "too_hard": "discuss_barriers",
    "not_attempted": "discuss_barriers",
    "on_track": "compare_next_week",
    "too_easy": "review_goals",
}


@dataclass(frozen=True)
class Observation:
    identifier: str
    version: int
    data: dict


class PlanDraftAgent:
    """Turn one unambiguous recent session into an exact reviewable template."""

    @staticmethod
    def requested(text):
        return bool(
            re.search(
                r"(?:复用|沿用|照着|按|根据)(?:我)?(?:最近一次|上一次|上次)", text
            )
        )

    @staticmethod
    def draft(text, observations):
        candidates = [
            o for o in observations if o.data.get("sets") or o.data.get("setDetails")
        ]
        requested = set(named_movements(text, {o.data["name"] for o in candidates}))
        if not requested and not re.search(
            r"(?:最近一次|上一次|上次)(?:的)?(?:力量)?训练", text
        ):
            raise ValueError("Specify a recorded exercise")
        rows = [o for o in candidates if not requested or o.data["name"] in requested]
        if not rows:
            raise ValueError("No matching workout")
        latest = max(o.data["date"] for o in rows)
        session = [o for o in rows if o.data["date"] == latest]
        if len({o.data.get("sessionId") or o.identifier for o in session}) != 1:
            raise ValueError("Ambiguous session")
        if requested - {o.data["name"] for o in session}:
            raise ValueError("Not one session")
        exercises = []
        for observation in session:
            row = observation.data
            if row.get("setDetails"):
                for (kg, reps), group in groupby(
                    row["setDetails"], key=lambda s: (s["weight"], s["reps"])
                ):
                    exercises.append(
                        {
                            "name": row["name"],
                            "weight": kg,
                            "reps": reps,
                            "sets": sum(1 for _ in group),
                        }
                    )
            elif row.get("amount") is not None:
                exercises.append(
                    {
                        "name": row["name"],
                        "weight": row["amount"],
                        "sets": row["sets"],
                        "reps": row["reps"],
                    }
                )
            else:
                raise ValueError("Incomplete session")
        return (
            {
                "title": "近期训练模板",
                "goal": "复核历史组次和负重，结合当前状态决定是否采用。",
                "exercises": exercises,
            },
            {o.identifier: o.version for o in session},
        )


def active_plans(db, uid):
    plans = db.execute(
        select(Record.id, Record.data)
        .where(
            Record.user_id == uid,
            Record.kind == "plan",
            Record.deleted.is_(False),
            Record.data["status"].as_string() == "active",
        )
        .order_by(Record.id)
    ).all()
    if not plans:
        return []
    # Feedback belongs to the snapshot originally accepted. A manually edited
    # plan cannot receive more feedback on that snapshot, or inherit its state.
    snapshots = dict(plans)
    lessons = {
        identifier: feedback
        for identifier, data, feedback in db.execute(
            select(
                Item.content["record_id"].as_string(),
                Item.content["data"],
                Item.content["feedback"],
            ).where(
                Item.user_id == uid,
                Item.category == "intervention",
                Item.content["record_id"].as_string().in_(snapshots.keys()),
            )
        )
        if data == snapshots.get(identifier)
    }
    return [
        {
            "record_id": identifier,
            "title": data["title"],
            "exercises": data["exercises"],
            "feedback": lessons.get(identifier) or [],
        }
        for identifier, data in plans
    ]


def pending_discomfort(db, uid):
    return any(
        plan["feedback"] and plan["feedback"][-1]["experience"] == "discomfort"
        for plan in active_plans(db, uid)
    )


def lifting(rows):
    """Group comparable strength observations. Keep partial known volume explicit."""
    groups = defaultdict(list)
    for _, w in rows:
        if w.get("setDetails") or w.get("sets"):
            groups[w["name"]].append(w)
    result = {}
    for name, group in groups.items():
        loads = [volume(w) for w in group]
        result[name] = {
            "days": len({w["date"] for w in group}),
            "sets": sum(len(w.get("setDetails", [])) or w["sets"] for w in group),
            "volume_kg": total(loads),
            "missing_loads": loads.count(None),
        }
    return result


class PlanReviewAgent:
    """Compare exact names only. Never infer weekly targets from a template."""

    @staticmethod
    def compare(exercises, observed, feedback, status="active"):
        grouped = defaultdict(int)
        for e in exercises:
            grouped[e["name"]] += e["sets"]
        stats = {}
        for name, sets in grouped.items():
            row = observed.get(name, {})
            stats[name] = {
                "template_sets": sets,
                "days": row.get("days", 0),
                "logged_sets": row.get("sets", 0),
                "known_volume_kg": row.get("volume_kg"),
                "missing_loads": row.get("missing_loads", 0),
            }
        action = (
            "ask_feedback"
            if stats and all(s["days"] for s in stats.values())
            else "verify_log"
        )
        if feedback:
            action = FEEDBACK_ACTIONS[feedback[-1]["experience"]]
        if status != "active":
            action = "inactive"
        return {
            "exercises": stats,
            "next_action": action,
            "guidance": ACTIONS[action],
            "current_status": status,
            "feedback_version": len(feedback),
        }

    @classmethod
    def review(cls, data):
        observations = lifting(data.workouts)
        plans, lines = [], []
        for plan in data.plans:
            result = cls.compare(plan["exercises"], observations, plan["feedback"])
            plans.append(
                {"record_id": plan["record_id"], "title": plan["title"], **result}
            )
            entries = [
                f"{display_label(name)}记录 {row['days']} 天 {row['logged_sets']} 组"
                if row["days"]
                else f"{display_label(name)}没有同名记录"
                for name, row in result["exercises"].items()
            ]
            lines.append(
                f"「{display_label(plan['title'])}」"
                + "，".join(entries[:8])
                + "。"
                + result["guidance"]
            )
        return Finding(
            {"plans": plans},
            "按计划中的动作名称汇总训练记录。\n" + "\n".join(lines[:5])
            if lines
            else "暂无激活计划，可以先查看并确认一份训练计划。",
            METHODS["plan_review"].papers,
        )

    @classmethod
    def intervention(cls, db, uid, content, today):
        approved = date.fromisoformat(content["date"])
        start, end = approved + timedelta(days=1), approved + timedelta(days=7)
        phase = (
            "complete" if today > end else "last_day" if today == end else "observing"
        )
        record = db.get(Record, (uid, content["record_id"]))
        status = "deleted"
        if record and not record.deleted and record.kind == "plan":
            status = record.data["status"]
            if status == "active" and record.data != content["data"]:
                status = "modified"
        rows = db.execute(
            select(Record.id, Record.data).where(
                Record.user_id == uid,
                Record.kind == "workout",
                Record.deleted.is_(False),
                Record.local_date.between(start, min(end, today)),
            )
        )
        result = cls.compare(
            content["data"]["exercises"],
            lifting(rows),
            content.get("feedback", []),
            status,
        )
        return {**result, "start": str(start), "end": str(end), "phase": phase}


def plan_review(data):
    return PlanReviewAgent.review(data)


GOAL_ROUTES = {
    "维持体重": (
        "weight",
        "record_weight",
        "下次在相近时段和条件下称重，回顾有值日均值。",
    ),
    "增肌": (
        "progression",
        "record_sets",
        "下次保留同名动作的重量和次数，回顾外负荷量。",
    ),
    "体能提升": (
        "activity",
        "record_duration",
        "下次记下项目、时长和距离，区分力量训练和计时活动。",
    ),
}


def current_goal(db, uid):
    """Only expose goal labels the Android client defines. Never send arbitrary strings."""
    record = db.execute(
        select(
            Record.data["goal"].as_string(), Record.data["adopted_goal"].as_string()
        ).where(Record.user_id == uid, Record.kind == "goal", Record.deleted.is_(False))
    ).first()
    if record and record[0] in GOAL_ROUTES:
        return record[0], record[0] == record[1]
    return None, False


def goal_review(data):
    goal, adopted = data.goal
    if goal in GOAL_ROUTES:
        _, action, guidance = GOAL_ROUTES[goal]
        text = (
            f"当前目标为「{goal}」。"
            + ("已采纳对应的记录计划。" if adopted else "")
            + guidance
        )
    else:
        action = "clarify_goal"
        text = "请先确认当前目标，支持增肌、维持体重或体能提升。"
    return Finding(
        {"goal": goal, "adopted": adopted, "next_action": action},
        text,
        ("monitoring",),
    )
