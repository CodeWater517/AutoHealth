import os
from functools import lru_cache

from sqlalchemy import create_engine
from sqlalchemy.engine import make_url
from sqlalchemy.orm import DeclarativeBase, Session


class Base(DeclarativeBase):
    pass


@lru_cache
def get_engine():
    url = make_url(os.environ["DATABASE_URL"])
    if url.drivername == "postgresql":
        url = url.set(drivername="postgresql+psycopg")
    if os.getenv("APP_ENV") == "production" and url.drivername != "postgresql+psycopg":
        raise RuntimeError("Production requires PostgreSQL")
    return create_engine(url, pool_pre_ping=True, hide_parameters=True)


def get_db():
    with Session(get_engine()) as db:
        yield db
