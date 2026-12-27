from datetime import date, datetime

from sqlalchemy import (
    JSON,
    BigInteger,
    DateTime,
    ForeignKey,
    Index,
    String,
)
from sqlalchemy.orm import Mapped, mapped_column

from .db import Base


class User(Base):
    __tablename__ = "users"
    id: Mapped[int] = mapped_column(primary_key=True, autoincrement=False)
    username: Mapped[str] = mapped_column(String(128), unique=True)
    password_hash: Mapped[str]
    failures: Mapped[int] = mapped_column(default=0)
    retry_after: Mapped[int] = mapped_column(BigInteger, default=0)
    change_cursor: Mapped[int] = mapped_column(BigInteger, default=0)


class Invitation(Base):
    __tablename__ = "invitations"
    code_hash: Mapped[str] = mapped_column(String(64), primary_key=True)
    expires: Mapped[int] = mapped_column(BigInteger)


class LoginSession(Base):
    __tablename__ = "login_sessions"
    id: Mapped[int] = mapped_column(primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"))
    access_hash: Mapped[str] = mapped_column(String(64), unique=True)
    refresh_hash: Mapped[str] = mapped_column(String(64), unique=True)
    access_until: Mapped[int] = mapped_column(BigInteger)
    refresh_until: Mapped[int] = mapped_column(BigInteger)


class Record(Base):
    __tablename__ = "records"
    __table_args__ = (Index("ix_records_date", "user_id", "local_date"),)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), primary_key=True)
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    kind: Mapped[str] = mapped_column(String(20))
    version: Mapped[int] = mapped_column(BigInteger)
    deleted: Mapped[bool]
    data: Mapped[dict] = mapped_column(JSON)
    local_date: Mapped[date | None]
    measured_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class Change(Base):
    __tablename__ = "changes"
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), primary_key=True)
    cursor: Mapped[int] = mapped_column(BigInteger, primary_key=True)
    record: Mapped[dict] = mapped_column(JSON)
    changed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    measured_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class Receipt(Base):
    __tablename__ = "receipts"
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), primary_key=True)
    op_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    fingerprint: Mapped[str] = mapped_column(String(64))
    result: Mapped[dict] = mapped_column(JSON)
