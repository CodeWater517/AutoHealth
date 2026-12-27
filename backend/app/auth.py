import secrets
from hashlib import sha256
from threading import BoundedSemaphore
from time import time
from typing import Annotated

from argon2 import PasswordHasher, Type
from argon2.exceptions import VerificationError
from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, Field, SecretStr
from sqlalchemy import delete, func, select, update
from sqlalchemy.orm import Session

from .db import get_db
from .models import Invitation, LoginSession, User
from .store import lock_user

hasher = PasswordHasher(type=Type.ID)
# Bound concurrent Argon2 allocations on the private 512 MiB service.
password_slots = BoundedSemaphore(2)
dummy_hash = hasher.hash(secrets.token_urlsafe(32))
router = APIRouter(prefix="/auth", tags=["auth"])
DB = Annotated[Session, Depends(get_db)]


class Credentials(BaseModel):
    model_config = ConfigDict(extra="forbid")
    username: str = Field(min_length=1, max_length=128)
    password: SecretStr = Field(min_length=1, max_length=1024)


class Registration(Credentials):
    username: str = Field(pattern=r"^1[3-9][0-9]{9}$")
    password: SecretStr = Field(min_length=12, max_length=128)
    invitation: SecretStr = Field(min_length=1, max_length=64)


class Refresh(BaseModel):
    model_config = ConfigDict(extra="forbid")
    refresh_token: SecretStr = Field(max_length=128)


class Tokens(BaseModel):
    access_token: str
    refresh_token: str


def digest(token: str):
    return sha256(token.encode()).hexdigest()


def denied():
    return HTTPException(
        401, "Invalid credentials", headers={"WWW-Authenticate": "Bearer"}
    )


def current_user(
    request: Request,
    db: DB,
    credentials: Annotated[
        HTTPAuthorizationCredentials | None, Depends(HTTPBearer(auto_error=False))
    ],
) -> User:
    if not credentials:
        raise denied()
    row = db.execute(
        select(User, LoginSession.id)
        .join(LoginSession)
        .where(
            LoginSession.access_hash == digest(credentials.credentials),
            LoginSession.access_until > int(time()),
        )
    ).one_or_none()
    if row is None:
        raise denied()
    user, request.state.session_id = row
    return user


Owner = Annotated[User, Depends(current_user)]


def generate_tokens(now: int):
    tokens = Tokens(
        access_token=secrets.token_urlsafe(32), refresh_token=secrets.token_urlsafe(48)
    )
    return tokens, {
        "access_hash": digest(tokens.access_token),
        "refresh_hash": digest(tokens.refresh_token),
        "access_until": now + 900,
        "refresh_until": now + 30 * 86400,
    }


@router.get("/account")
def account(user: Owner):
    return {"can_invite": user.id == 1}


@router.post("/invitation")
def invite(db: DB, user: Owner):
    if user.id != 1:
        raise HTTPException(403, "Owner only")
    lock_user(db, user)
    code = secrets.token_hex(8)
    db.execute(delete(Invitation))
    db.add(Invitation(code_hash=digest(code), expires=int(time()) + 86400))
    db.commit()
    return {"invitation": code}


@router.post("/register")
def register(body: Registration, db: DB) -> Tokens:
    password = body.password.get_secret_value()
    if len(password.strip()) < 12:
        raise HTTPException(422, "Invalid password")
    now = int(time())
    # Only one code is outstanding. Consume it and create the account and
    # session in the same transaction. Concurrent claims cannot both succeed.
    claim = db.scalar(
        delete(Invitation)
        .where(
            Invitation.code_hash == digest(body.invitation.get_secret_value()),
            Invitation.expires > now,
        )
        .returning(Invitation.code_hash)
    )
    if not claim:
        raise HTTPException(403, "Invalid invitation")
    if db.scalar(select(User.id).where(User.username == body.username)):
        raise HTTPException(409, "Account already exists")
    uid = db.scalar(select(func.max(User.id))) or 1
    with password_slots:
        user = User(
            id=uid + 1, username=body.username, password_hash=hasher.hash(password)
        )
    db.add(user)
    db.flush()
    return start_session(db, user, now)


@router.post("/login")
def login(body: Credentials, db: DB) -> Tokens:
    user = db.scalar(
        select(User).where(User.username == body.username).with_for_update()
    )
    now = int(time())
    if user and user.retry_after > now:
        raise HTTPException(
            429, "Try again later", headers={"Retry-After": str(user.retry_after - now)}
        )
    with password_slots:
        try:
            valid = hasher.verify(
                user.password_hash if user else dummy_hash,
                body.password.get_secret_value(),
            )
        except VerificationError:
            valid = False
    if not user:
        raise denied()
    if not valid:
        user.failures += 1
        if user.failures >= 5:
            user.failures = 0
            user.retry_after = now + 60
        db.commit()
        raise denied()
    return start_session(db, user, now)


def start_session(db: Session, user: User, now: int) -> Tokens:
    user.failures = user.retry_after = 0
    db.execute(delete(LoginSession).where(LoginSession.refresh_until <= now))
    tokens, values = generate_tokens(now)
    # SQLite can recycle the last deleted rowid immediately after logout.
    # The per-login coach context must never reattach to a later login.
    if db.get_bind().dialect.name == "sqlite":
        values["id"] = secrets.randbits(62) + 1
    db.add(LoginSession(user_id=user.id, **values))
    db.commit()
    return tokens


@router.post("/refresh")
def refresh(body: Refresh, db: DB) -> Tokens:
    now = int(time())
    tokens, values = generate_tokens(now)
    rotated = db.scalar(
        update(LoginSession)
        .where(
            LoginSession.refresh_hash == digest(body.refresh_token.get_secret_value()),
            LoginSession.refresh_until > now,
        )
        .values(**values)
        .returning(LoginSession.id)
    )
    if rotated is None:
        raise denied()
    db.commit()
    return tokens


@router.post("/logout", status_code=204)
def logout(request: Request, db: DB, user: Owner):
    db.execute(
        delete(LoginSession).where(
            LoginSession.id == request.state.session_id,
            LoginSession.user_id == user.id,
        )
    )
    db.commit()
