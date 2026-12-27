import json
import os
import time
from copy import deepcopy
from datetime import datetime, timedelta
from typing import Literal
from uuid import uuid4

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import StreamingResponse
from pydantic import (
    Field,
    TypeAdapter,
    ValidationError,
    field_validator,
    model_validator,
)
from sqlalchemy import select

from .. import memory
from ..analytics import summarize
from ..auth import DB, Owner
from ..models import Record
from ..schemas import SCHEMAS, Id, Mutation, Strict, Version, zone
from ..store import apply, lock_user
from . import gateway, knowledge, photo
from .coaching import PlanDraftAgent, PlanReviewAgent, pending_discomfort
from .evidence import EDITION, METHODS, PAPERS, catalogue
from .models import Item
from .provenance import corroborate, local_entry, measurement, validate_plan
from .response import constrain_plan, generate_text, reply, structured_json
from .skills import SKILLS, prefers_local, private_input, safety_reply
from .tools import TOOLS
from .workflow import VERSION, SuperAgent

router = APIRouter(prefix="/ai", tags=["coach"])


def export_data(db, user):
    return {
        "items": [
            {
                "id": r.id,
                "category": r.category,
                "created": r.created,
                "content": r.content,
            }
            for r in db.scalars(
                select(Item).filter_by(user_id=user.id).order_by(Item.created)
            )
        ]
    }


class Query(Strict):
    text: str = Field(min_length=1, max_length=3000, pattern=r"\S")
    timezone: str = "Asia/Shanghai"
    alt: bool = False
    mode: Literal["chat", "weekly"] = "chat"
    local_only: bool = False

    @model_validator(mode="after")
    def respect_opt_out(self):
        self.local_only = self.local_only or prefers_local(self.text)
        return self

    @field_validator("timezone")
    @classmethod
    def valid(cls, value):
        zone(value)
        return value


class Parse(Query):
    kind: Literal["workout", "nutrition", "plan", "health"]


class Decision(Strict):
    id: Id
    accept: bool


class Feedback(Strict):
    op_id: Id
    base_version: Version
    confirmed: bool
    experience: Literal[
        "on_track", "too_easy", "too_hard", "not_attempted", "discomfort"
    ]

    @field_validator("confirmed")
    @classmethod
    def require_confirmation(cls, value):
        if not value:
            raise ValueError("Owner confirmation required")
        return value


class Document(Strict):
    title: str = Field(min_length=1, max_length=200)
    source: str = Field(min_length=1, max_length=500)
    content: str = Field(min_length=1, max_length=100000)
    local_only: bool = False


def items(db, user, category, n=50):
    return db.scalars(
        select(Item)
        .filter_by(user_id=user.id, category=category)
        .order_by(Item.created.desc())
        .limit(n)
    ).all()


def save(db, uid, cat, content, *, scope=None):
    entry = Item(user_id=uid, category=cat, content=content, keywords=scope)
    db.add(entry)
    db.flush()
    return entry.id


def start(request, *, local=False):
    if not local and not gateway.enabled(request.alt):
        raise HTTPException(503, "AI provider unavailable")
    return {
        "model": "local" if local else gateway.config(request.alt)[0],
        "tokens": 0 if local else None,
        "version": VERSION,
        "started": time.monotonic(),
    }


def trace(db, uid, usage, status):
    usage["duration_ms"] = round((time.monotonic() - usage["started"]) * 1000)
    save(
        db,
        uid,
        "run",
        {k: v for k, v in usage.items() if k != "started"} | {"status": status},
    )
    db.commit()


@router.get("/status")
def status(user: Owner):
    return {
        "enabled": gateway.enabled(),
        "photo": photo.available(),
        "photo_items": photo.available(),
        "alternative": gateway.enabled(True),
        "version": VERSION,
        "evidence_edition": EDITION,
        "agents": [
            agent.__name__ for agent in (SuperAgent, PlanDraftAgent, PlanReviewAgent)
        ],
        "tools": list(TOOLS),
        "skills": list(SKILLS),
        "embedding": bool(os.getenv("AI_EMBED_MODEL")),
        "long_term_memory": {
            "enabled": memory.DisabledMemory.enabled,
            "version": memory.VERSION,
        },
    }


@router.post("/photo")
def photo_draft(db: DB, user: Owner, request: photo.PhotoRequest):
    """No proposal, chat turn or record. Client must preview and use ordinary sync."""
    uid = user.id
    db.rollback()
    encoded, day = photo.prepare(request)
    usage = {
        "model": gateway.photo_model(),
        "tokens": None,
        "skill": "photo",
        "version": VERSION,
        "started": time.monotonic(),
    }
    try:
        draft = photo.draft(request, encoded, day, usage)
    except (ValueError, TypeError, KeyError, RecursionError):
        trace(db, uid, usage, "invalid")
        raise HTTPException(422, "No single valid record recognized") from None
    except Exception:  # noqa: BLE001 - SDK errors may contain private request payloads.
        trace(db, uid, usage, "failed")
        raise HTTPException(502, "Photo provider unavailable") from None
    trace(db, uid, usage, "ok")
    return draft


@router.post("/analysis")
def analysis(db: DB, user: Owner, request: Query):
    """Local-only reproducible analysis. No chat history, model, embedding or writes."""
    report = SuperAgent(db, user, request, offline=True).run()
    return {
        **report.metadata(),
        "version": VERSION,
        "metrics": {k: v.metrics for k, v in report.findings.items()},
        "answer": report.facts()
        or "可指定训练、计时运动、饮食、恢复或体重来分析记录。",
    }


@router.get("/evidence")
def evidence(user: Owner, tool: str | None = None):
    """Versioned, server-curated sources only. No private knowledge retrieval."""
    if tool is not None and tool not in METHODS:
        raise HTTPException(404, "Unknown analysis method")
    return catalogue((tool,) if tool else METHODS)


@router.get("/runs")
def runs(db: DB, user: Owner):
    return {
        "runs": [dict(r.content, created=r.created) for r in items(db, user, "run")]
    }


@router.get("/history")
def history(db: DB, user: Owner):
    return {
        "history": [
            dict(r.content, created=r.created)
            for r in reversed(items(db, user, "chat"))
        ],
        "proposals": [
            dict(r.content, id=r.id)
            for r in db.scalars(
                select(Item)
                .where(
                    Item.user_id == user.id,
                    Item.category == "proposal",
                    Item.content["status"].as_string() == "pending",
                )
                .order_by(Item.created.desc(), Item.id.desc())
                .limit(50)
            )
        ],
    }


@router.get("/knowledge")
def documents(db: DB, user: Owner):
    sources = {}
    for r in db.scalars(select(Item).filter_by(user_id=user.id, category="chunk")):
        key = r.content["title"], r.content["source"]
        sources[key] = sources.get(key, 0) + 1
    return {
        "documents": [
            {"title": k[0], "source": k[1], "chunks": n} for k, n in sources.items()
        ]
    }


@router.post("/knowledge")
def add(db: DB, user: Owner, doc: Document):
    try:
        return {
            "chunks": knowledge.ingest(
                db,
                user.id,
                doc.title,
                doc.source,
                [doc.content],
                local_only=doc.local_only,
            )
        }
    except Exception:  # noqa: BLE001 - keep SDK-specific errors and secrets out of logs and replies
        db.rollback()
        raise HTTPException(422, "Cannot index this document") from None


def chat_events(db, user, request, usage, *, scope=None, today=None, before_save=None):
    uid = user.id
    try:
        report = SuperAgent(db, user, request, scope=scope, today=today).run()
        db.rollback()  # release the connection before waiting for the provider
        metadata = report.metadata()
        usage.update(metadata, mode=request.mode)
        # Run history carries publication identifiers, never private source names.
        usage["references"] = [PAPERS[p].reference() for p in report.papers()]
        usage["reference_types"] = ["reviewed"] * len(usage["references"])
        parts = []
        for fragment in reply(report, request, usage):
            parts.append(fragment)
            yield {"delta": fragment}
        answer = "".join(parts)
        if not answer.strip():
            raise ValueError()
        result = dict(
            metadata,
            answer=answer,
            question="（已隐藏隐私信息）"
            if private_input(request.text)
            else request.text,
            mode=request.mode,
            focus=report.focus[0] if len(report.focus) == 1 else None,
            exercises=list(report.focus),
        )
        if before_save is not None:
            before_save()
        save(db, uid, "chat", result, scope=scope)
        trace(db, uid, usage, "fallback" if usage.get("fallback") else "ok")
        yield {"result": result}
    except Exception:  # noqa: BLE001 - keep provider errors and secrets out of replies
        db.rollback()
        trace(db, uid, usage, "failed")
        yield {"error": "模型暂时不可用，请稍后重试"}


@router.post("/chat")
def chat(db: DB, user: Owner, request: Query, http: Request):
    scope = (
        f"chat/{http.state.session_id}/{request.alt}"
        if request.mode == "chat"
        else None
    )
    usage = start(request, local=request.local_only or bool(safety_reply(request.text)))
    return StreamingResponse(
        (
            "data: " + json.dumps(event, ensure_ascii=False) + "\n\n"
            for event in chat_events(db, user, request, usage, scope=scope)
        ),
        media_type="text/event-stream",
        headers={"X-Accel-Buffering": "no"},
    )


@router.post("/parse")
def parse(db: DB, user: Owner, request: Parse):
    uid = user.id
    reuse = request.kind == "plan" and PlanDraftAgent.requested(request.text)
    usage = start(
        request,
        local=request.local_only
        or reuse
        or request.kind == "health"
        or bool(safety_reply(request.text)),
    )
    usage["skill"] = request.kind
    today = datetime.now(zone(request.timezone)).date()
    instructions = {
        "workout": "只提取单个已完成的动作。输出 name、setDetails 数组（每组 weight 千克、reps 次数、可选 rpe）或有氧 duration 分钟、可选 distance 千米。多动作或缺关键数据输出空对象。不得猜测重量和次数。",
        "nutrition": "逐字提取餐食 name、明确出现的 meal 及原文明确给出的 amount 千卡、protein、carbs、fat 克数。禁止估算，缺失项省略。",
        "plan": "生成计划，输出 title、goal 和非空 exercises 数组，每项 name、sets、reps、可选 weight。只能复用近期同名动作已记录的负重，不确定则省略。",
    }
    try:
        if safety_reply(request.text):
            usage.update(skill="safety", model="local", tokens=0)
            raise ValueError()
        context = {}
        references = []
        sources = {}
        if request.kind == "plan":
            if request.local_only and not reuse:
                raise ValueError("A local plan needs a recorded template")
            if pending_discomfort(db, uid):
                usage.update(skill="safety", model="local", tokens=0)
                raise ValueError()
            report = SuperAgent(db, user, request, today=today, offline=reuse).run()
            context = report.context
            references = [PAPERS["resistance"].reference()]
            instructions["plan"] += PAPERS["resistance"].scope
            usage.update(
                tools=list(report.findings),
                references=references,
                papers=["resistance"],
            )
        db.rollback()
        if reuse:
            data, sources = PlanDraftAgent.draft(request.text, report.observed)
        elif request.kind == "health":
            data = measurement(request.text, today)
            data["timezone"] = request.timezone
        elif request.local_only:
            data = local_entry(request.kind, request.text)
        else:
            prompt = (
                "仅输出一个 JSON 对象。"
                + instructions[request.kind]
                + f"本地日期 {today}，如明确其他日期用 date 字段。用户数据："
                + json.dumps([request.text, context], ensure_ascii=False)
            )
            raw = "".join(
                generate_text(prompt, usage, alt=request.alt, structured=True)
            )
            data = structured_json(raw)
        if not isinstance(data, dict):
            raise TypeError()
        if request.kind == "plan":
            data["status"] = "active"
            if not data.get("exercises"):
                raise ValueError()
        elif request.kind != "health":
            corroborate(request.kind, request.text, data, today)
            data.update(
                timezone=request.timezone,
                source="本地解析" if request.local_only else "AI 解析",
            )
        SCHEMAS[request.kind].model_validate(data)
        if request.kind == "plan":
            validate_plan(data, generated=not reuse)
            constrain_plan(data, report.observed)
        content = {
            "kind": request.kind,
            "data": data,
            "raw_text": request.text,
            "references": references,
            "status": "pending",
            "timezone": request.timezone,
            "version": VERSION,
            **({"workout_versions": sources} if sources else {}),
        }
        identifier = save(db, uid, "proposal", content)
        trace(db, uid, usage, "ok")
        return dict(content, id=identifier)
    except (
        ValueError,
        TypeError,
        KeyError,
        AttributeError,
        RecursionError,
        ValidationError,
    ):
        db.rollback()
        trace(db, uid, usage, "invalid")
        raise HTTPException(422, "Incomplete or invalid proposal") from None
    except Exception:  # noqa: BLE001 - keep SDK-specific errors and secrets out of logs and replies
        db.rollback()
        trace(db, uid, usage, "failed")
        raise HTTPException(502, "Provider unavailable") from None


SOURCE_VERSIONS = TypeAdapter(dict[Id, Version])


def recheck_plan(db, user, proposal):
    """Called under the sync lock. Never regenerate a different draft on approval."""
    draft = deepcopy(proposal["data"])
    zone(proposal.get("timezone", "Asia/Shanghai"))
    if not draft["exercises"]:
        raise ValueError("No exercises")
    if pending_discomfort(db, user.id):
        raise HTTPException(409, "Review current plan feedback")
    if not proposal.get("version"):
        return  # Existing unversioned previews have no structured provenance.
    query = Parse(kind="plan", text=proposal["raw_text"], timezone=proposal["timezone"])
    versions = SOURCE_VERSIONS.validate_python(
        proposal.get("workout_versions", {}), strict=True
    )
    reuse = PlanDraftAgent.requested(query.text)
    if reuse != bool(versions) or safety_reply(query.text):
        raise ValueError("Invalid plan metadata")
    validate_plan(draft, generated=not reuse)
    if not reuse and all(x.get("weight") is None for x in draft["exercises"]):
        return
    day = datetime.now(zone(query.timezone)).date()
    report = SuperAgent(db, user, query, today=day, offline=True).run()
    if reuse:
        # A newly added set or another session can invalidate the selection
        # even when every previously selected record still has the same version.
        try:
            template, current = PlanDraftAgent.draft(query.text, report.observed)
        except ValueError:
            raise HTTPException(
                409, "Training session changed. Preview again."
            ) from None
        if versions != current or {**template, "status": "active"} != draft:
            raise HTTPException(409, "Training record changed. Preview again.")
    constrain_plan(draft, report.observed)
    if draft != proposal["data"]:
        raise HTTPException(409, "Plan measurements changed. Preview again.")


@router.post("/confirm")
def confirm(db: DB, user: Owner, body: Decision):
    lock_user(db, user)
    row = db.scalar(
        select(Item)
        .filter_by(id=body.id, category="proposal", user_id=user.id)
        .with_for_update()
    )
    if not row:
        raise HTTPException(404, "Unknown proposal")
    proposed = row.content
    if not isinstance(proposed, dict) or "status" not in proposed:
        raise HTTPException(422, "Invalid saved proposal")
    status = "accepted" if body.accept else "rejected"
    if proposed["status"] == status:
        return proposed
    if proposed["status"] != "pending":
        raise HTTPException(409, "Already resolved")
    if body.accept:
        record_id = str(uuid4())
        try:
            if proposed["kind"] not in ("plan", "nutrition", "health", "workout"):
                raise ValueError()
            mutation = Mutation(
                op_id=row.id,
                id=record_id,
                kind=proposed["kind"],
                data=proposed["data"],
                base_version=0,
            )
            if proposed["kind"] == "plan":
                recheck_plan(db, user, proposed)
        except (ValueError, TypeError, KeyError):
            raise HTTPException(422, "Invalid saved proposal") from None
        result = apply(db, user, mutation)
        if result["status"] != "applied":
            raise HTTPException(409, "Version conflict")
        proposed = dict(proposed, record_id=record_id)
        if proposed["kind"] == "plan":
            timezone = proposed.get("timezone", "Asia/Shanghai")
            day = datetime.now(zone(timezone)).date()
            baseline = summarize(db, user, day, 7)
            save(
                db,
                user.id,
                "intervention",
                {
                    "data": proposed["data"],
                    "record_id": record_id,
                    "date": str(day),
                    "timezone": timezone,
                    "baseline": json.loads(json.dumps(baseline, default=str)),
                },
            )
    row.content = dict(proposed, status=status)
    result = row.content
    db.commit()
    return result


@router.get("/interventions")
def outcomes(db: DB, user: Owner):
    results = []
    for item in items(db, user, "intervention"):
        day = datetime.fromisoformat(item.content["date"]).date()
        end = day + timedelta(days=7)
        today = datetime.now(zone(item.content.get("timezone", "Asia/Shanghai"))).date()
        after = summarize(db, user, end, 7) if today >= end else None
        review = PlanReviewAgent.intervention(db, user.id, item.content, today)
        results.append(
            dict(
                item.content,
                after=after,
                review=review,
                feedback=item.content.get("feedback", []),
            )
        )
    return {"interventions": results}


@router.post("/interventions/{record_id}/feedback")
def feedback(db: DB, user: Owner, record_id: Id, body: Feedback):
    """User-confirmed coaching feedback, separate from Android sync records."""
    lock_user(db, user)
    item = db.scalar(
        select(Item)
        .where(
            Item.user_id == user.id,
            Item.category == "intervention",
            Item.content["record_id"].as_string() == record_id,
        )
        .with_for_update()
    )
    if not item:
        raise HTTPException(404, "Unknown intervention")
    entries = item.content.get("feedback", [])
    for old in entries:
        if old["op_id"] == body.op_id:
            if (
                old["experience"] != body.experience
                or old["version"] != body.base_version + 1
            ):
                raise HTTPException(409, "Feedback operation changed")
            return old
    plan = db.get(Record, (user.id, record_id))
    if (
        not plan
        or plan.deleted
        or plan.kind != "plan"
        or plan.data["status"] != "active"
        or plan.data != item.content["data"]
        or body.base_version != len(entries)
    ):
        raise HTTPException(409, "Plan or feedback changed")
    day = datetime.now(zone(item.content.get("timezone", "Asia/Shanghai"))).date()
    entry = {
        "op_id": body.op_id,
        "experience": body.experience,
        "version": len(entries) + 1,
        "date": str(day),
    }
    item.content = {**item.content, "feedback": [*entries, entry]}
    db.commit()
    return entry
