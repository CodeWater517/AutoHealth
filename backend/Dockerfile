FROM ghcr.io/astral-sh/uv:0.12.1 AS uv
FROM python:3.12-slim-bookworm AS build
COPY --from=uv /uv /usr/local/bin/uv
WORKDIR /srv
COPY pyproject.toml uv.lock ./
ARG INSTALL_AI=false
RUN case "$INSTALL_AI" in \
    true) uv sync --locked --no-dev --no-cache --extra ai ;; \
    siliconflow) uv sync --locked --no-dev --no-cache --extra siliconflow ;; \
    false) uv sync --locked --no-dev --no-cache ;; \
    *) exit 1 ;; esac

FROM python:3.12-slim-bookworm
WORKDIR /srv
ENV PATH="/srv/.venv/bin:$PATH" PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 HOME=/tmp
COPY --from=build /srv/.venv .venv
COPY alembic.ini .
COPY alembic alembic
COPY app app
USER 10001:10001
CMD ["uvicorn","app.main:app","--host","0.0.0.0","--port","8000","--workers","1","--no-access-log","--no-proxy-headers"]
