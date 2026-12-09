from datetime import UTC, date, datetime
from typing import Annotated
from uuid import UUID, uuid4

from fastapi import APIRouter, HTTPException, Query
from pydantic import Field, ValidationError
from sqlalchemy import select

from .analytics import summarize
from .auth import DB, Owner
from .models import Change, Record
from .schemas import SINGLETONS, Id, Mutation, Strict, Sync, SyncResponse, Version, zone
from .store import apply, cursor_key, lock_user, snapshot, synchronize

router = APIRouter()


@router.post("/sync", response_model=SyncResponse)
def sync(db: DB, user: Owner, body: Sync):
    return synchronize(db, user, body)


@router.get("/analytics")
def analytics(
    db: DB,
    user: Owner,
    days: Annotated[int, Query(ge=1, le=366)] = 7,
    end: date | None = None,
    timezone: str = "Asia/Shanghai",
):
    try:
        tz = zone(timezone)
        last = end or datetime.now(tz).date()
        return summarize(db, user, last, days)
    except (OverflowError, ValueError) as exc:
        raise HTTPException(422, "Invalid date range or timezone") from exc


def iso_utc(value):
    if value is not None:
        if value.tzinfo is None:
            value = value.replace(tzinfo=UTC)
        return value.astimezone(UTC).isoformat().replace("+00:00", "Z")


@router.get("/export")
def export(db: DB, user: Owner):
    lock_user(db, user)
    records = db.scalars(
        select(Record).where(Record.user_id == user.id).order_by(Record.id)
    )
    changes = db.scalars(
        select(Change).where(Change.user_id == user.id).order_by(Change.cursor)
    )
    payload = {
        "schema_version": 1,
        "exported_at": iso_utc(datetime.now(UTC)),
        "cursor": user.change_cursor,
        "cursor_key": cursor_key(db, user.id, user.change_cursor),
        "records": [snapshot(row) for row in records],
        "history": [
            {
                "cursor": c.cursor,
                "changed_at": iso_utc(c.changed_at),
                "measured_at": iso_utc(c.measured_at),
                "record": c.record,
            }
            for c in changes
        ],
    }
    try:
        from .intelligence import export_data
    except ModuleNotFoundError as exc:
        if exc.name != "app.intelligence":
            raise
    else:
        payload["intelligence"] = export_data(db, user)
    return payload


class Create(Strict):
    id: Id | None = None
    op_id: Id = Field(default_factory=lambda: str(uuid4()))
    data: dict


class Replace(Strict):
    op_id: Id = Field(default_factory=lambda: str(uuid4()))
    data: dict
    base_version: Version


def read(db, user, kind, id):
    row = db.get(Record, (user.id, str(id)))
    if not row or row.deleted or row.kind != kind:
        raise HTTPException(404, "Record not found")
    return snapshot(row)


def write(db, user, kind, id, op_id, base_version, data=None):
    try:
        mutation = Mutation(
            id=str(id),
            op_id=str(op_id),
            kind=kind,
            base_version=base_version,
            deleted=data is None,
            data=data if data is not None else {},
        )
    except ValidationError as exc:
        raise HTTPException(422, "Invalid record") from exc
    lock_user(db, user)
    result = apply(db, user, mutation)
    db.commit()
    if result["status"] == "conflict":
        raise HTTPException(409, detail=result["record"])
    return result["record"]


@router.get("/profile")
def get_profile(db: DB, user: Owner):
    return read(db, user, "profile", SINGLETONS["profile"])


@router.put("/profile")
def put_profile(db: DB, user: Owner, body: Replace):
    return write(
        db,
        user,
        "profile",
        SINGLETONS["profile"],
        body.op_id,
        body.base_version,
        body.data,
    )


@router.delete("/profile")
def delete_profile(
    db: DB,
    user: Owner,
    base_version: Annotated[int, Query(gt=0)],
    op_id: UUID | None = None,
):
    return write(
        db, user, "profile", SINGLETONS["profile"], op_id or uuid4(), base_version
    )


def register(path, kind):
    routes = APIRouter(prefix="/" + path, tags=[kind])

    @routes.get("")
    def list_records(db: DB, user: Owner):
        rows = db.scalars(
            select(Record)
            .where(
                Record.user_id == user.id,
                Record.kind == kind,
                Record.deleted.is_(False),
            )
            .order_by(Record.id)
        )
        return [snapshot(row) for row in rows]

    @routes.get("/{id}")
    def get_record(db: DB, user: Owner, id: UUID):
        return read(db, user, kind, id)

    @routes.post("")
    def create_record(db: DB, user: Owner, body: Create):
        # Default to op_id so duplicate creation attempts resolve to the same ID.
        return write(
            db,
            user,
            kind,
            body.id or SINGLETONS.get(kind, body.op_id),
            body.op_id,
            0,
            body.data,
        )

    @routes.put("/{id}")
    def replace_record(db: DB, user: Owner, id: UUID, body: Replace):
        return write(db, user, kind, id, body.op_id, body.base_version, body.data)

    @routes.delete("/{id}")
    def delete_record(
        db: DB,
        user: Owner,
        id: UUID,
        base_version: Annotated[int, Query(gt=0)],
        op_id: UUID | None = None,
    ):
        return write(db, user, kind, id, op_id or uuid4(), base_version)

    router.include_router(routes)


for path, kind in [
    ("goals", "goal"),
    ("health", "health"),
    ("exercises", "exercise"),
    ("workouts", "workout"),
    ("plans", "plan"),
    ("nutrition", "nutrition"),
]:
    register(path, kind)
