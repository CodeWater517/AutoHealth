import os

from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from .auth import hasher
from .db import get_engine
from .models import User


def bootstrap(db: Session, username: str, password: str):
    if db.get(User, 1):
        return
    if not (
        1 <= len(username.strip()) <= 128
        and 12 <= len(password) <= 1024
        and password.strip()
    ):
        raise SystemExit("Set ADMIN_USERNAME (1–128) and ADMIN_PASSWORD (12–1024)")
    db.add(User(id=1, username=username.strip(), password_hash=hasher.hash(password)))
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        if not db.get(User, 1):
            raise


if __name__ == "__main__":
    with Session(get_engine()) as db:
        bootstrap(db, os.getenv("ADMIN_USERNAME", ""), os.getenv("ADMIN_PASSWORD", ""))
