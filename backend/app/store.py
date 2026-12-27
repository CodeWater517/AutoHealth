import json
from datetime import UTC, date, datetime
from hashlib import sha256

from fastapi import HTTPException
from sqlalchemy import select, update
from sqlalchemy.orm import Session

from .models import Change, Receipt, Record, User
from .schemas import Mutation, Sync, instant


def lock_user(db: Session, user: User):
    # Allocate cursors under the same row lock as the write. Uncommitted
    # transactions can never leave holes behind a cursor observed by a reader.
    if db.get_bind().dialect.name == "sqlite":
        db.execute(
            update(User)
            .where(User.id == user.id)
            .values(change_cursor=User.change_cursor)
        )
    db.refresh(user, with_for_update=True)


def snapshot(record: Record):
    return {
        key: getattr(record, key)
        for key in ("id", "kind", "version", "deleted", "data")
    }


def apply(db: Session, user: User, mutation: Mutation):
    """Caller holds lock_user until commit, including any associated AI approval."""
    raw = json.dumps(mutation.model_dump(), sort_keys=True, separators=(",", ":"))
    fingerprint = sha256(raw.encode()).hexdigest()
    receipt = db.get(Receipt, (user.id, mutation.op_id))
    if receipt:
        if receipt.fingerprint != fingerprint:
            raise HTTPException(409, "Operation ID reused with different payload")
        return receipt.result
    row = db.get(Record, (user.id, mutation.id))
    if row and row.kind != mutation.kind:
        raise HTTPException(409, "Record kind cannot change")
    if row is None:
        row = Record(
            user_id=user.id,
            id=mutation.id,
            kind=mutation.kind,
            version=0,
            deleted=True,
            data={},
        )
    status = "conflict"
    if mutation.base_version == row.version:
        status = "applied"
        row.version += 1
        row.deleted = mutation.deleted
        data = {} if row.deleted else mutation.data
        # A legacy client may change a note or date without knowing foodDetail.
        # Never carry the previous ingredients over to a different meal.
        if (
            row.kind == "nutrition"
            and not row.deleted
            and "foodDetail" not in data
            and row.data.get("foodDetail")
            and row.data.get("name") == data.get("name")
        ):
            detail = row.data["foodDetail"]
            if any(
                row.data.get(k) != data.get(k)
                for k in ("amount", "protein", "carbs", "fat")
            ):
                detail = {**detail, "manualTotals": True}
            data = {**data, "foodDetail": detail}
        row.data = data
        row.local_date = (
            date.fromisoformat(row.data["date"]) if "date" in row.data else None
        )
        row.measured_at = instant(row.data)
        db.add(row)
        user.change_cursor += 1
        db.add(
            Change(
                user_id=user.id,
                cursor=user.change_cursor,
                record=snapshot(row),
                changed_at=datetime.now(UTC),
                measured_at=row.measured_at,
            )
        )
    result = {"op_id": mutation.op_id, "status": status, "record": snapshot(row)}
    db.add(
        Receipt(
            user_id=user.id,
            op_id=mutation.op_id,
            fingerprint=fingerprint,
            result=result,
        )
    )
    db.flush()
    return result


def cursor_key(db: Session, user_id: int, cursor: int) -> str | None:
    """An old backup may have been advanced past a client's cursor by another device."""
    if not cursor:
        return None
    change = db.get(Change, (user_id, cursor))
    if not change:
        raise HTTPException(409, "Sync history changed")
    changed = change.changed_at
    if changed.tzinfo is None:
        changed = changed.replace(tzinfo=UTC)
    raw = json.dumps(
        [changed.astimezone(UTC).isoformat(), change.record],
        sort_keys=True,
        separators=(",", ":"),
    )
    return sha256(raw.encode()).hexdigest()


def synchronize(db: Session, user: User, body: Sync):
    lock_user(db, user)
    if body.cursor > user.change_cursor:
        raise HTTPException(409, "Cursor ahead of server")
    if body.cursor_key is not None and body.cursor_key != cursor_key(
        db, user.id, body.cursor
    ):
        raise HTTPException(409, "Sync history changed")
    results = [apply(db, user, m) for m in body.mutations]
    page = db.scalars(
        select(Change)
        .where(Change.user_id == user.id, Change.cursor > body.cursor)
        .order_by(Change.cursor)
        .limit(100)
    ).all()
    cursor = page[-1].cursor if page else body.cursor
    changes = [item.record for item in page]
    has_more = cursor < user.change_cursor
    key = cursor_key(db, user.id, cursor)
    db.commit()
    return {
        "cursor": cursor,
        "cursor_key": key,
        "has_more": has_more,
        "results": results,
        "changes": changes,
    }
