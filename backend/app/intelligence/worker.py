"""Opt-in, single-account Sunday report. PostgreSQL lease allows safe restarts."""

import logging
import time
from datetime import datetime, timedelta
from uuid import NAMESPACE_URL, uuid5
from zoneinfo import ZoneInfo

from sqlalchemy.orm import Session

from ..db import get_engine
from ..models import User
from ..store import lock_user
from . import Item, Query, chat_events, gateway, start


def tick(engine, now):
    if now.weekday() != 6 or now.hour < 20 or not gateway.enabled():
        return False
    key = str(uuid5(NAMESPACE_URL, "autohealth/weekly/" + now.date().isoformat()))
    with Session(engine) as db:
        user = db.get(User, 1)
        if not user:
            return False
        lock_user(db, user)
        job = db.get(Item, key)
        if not job:
            job = Item(
                id=key, user_id=user.id, category="weekly", content={"attempt": 0}
            )
            db.add(job)
        state = job.content
        if (
            state.get("done")
            or state["attempt"] >= 3
            or state.get("until", 0) > now.timestamp()
        ):
            return False
        job.content = {
            "attempt": state["attempt"] + 1,
            "until": (now + timedelta(minutes=15)).timestamp(),
        }
        db.commit()
        request = Query(text="本周训练、营养和恢复周报", mode="weekly")
        done = any(
            "result" in event
            for event in chat_events(
                db, user, request, start(request), today=now.date()
            )
        )
        job.content = dict(job.content, done=done)
        db.commit()
        return done


if __name__ == "__main__":
    if not gateway.enabled():
        raise SystemExit("Provide model and secret before enabling weekly reports")
    while True:
        try:
            tick(get_engine(), datetime.now(ZoneInfo("Asia/Shanghai")))
        except Exception:  # noqa: BLE001 - keep SDK-specific errors and secrets out of logs and replies
            logging.getLogger(__name__).error(
                "Weekly report failed; will retry with the database lease"
            )
        time.sleep(300)
