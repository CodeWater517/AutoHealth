import os

from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError

from . import auth, routes
from .auth import DB

production = os.getenv("APP_ENV") == "production"
app = FastAPI(
    title="AutoHealth",
    version="0.1.2",
    openapi_url=None if production else "/openapi.json",
    redoc_url=None,
)
app.include_router(auth.router, prefix="/api/v1")
app.include_router(routes.router, prefix="/api/v1")
try:
    from .intelligence import router
except ModuleNotFoundError as exc:
    if exc.name != "app.intelligence":
        raise
else:
    app.include_router(router, prefix="/api/v1")


@app.exception_handler(RequestValidationError)
async def validation_error(request, exc):
    # Validation inputs can include credentials or private health notes.
    return JSONResponse({"detail": "Invalid request"}, status_code=422)


@app.exception_handler(SQLAlchemyError)
async def database_error(request, exc):
    return JSONResponse({"detail": "Database unavailable"}, status_code=503)


@app.middleware("http")
async def private_responses(request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "no-store"
    return response


@app.get("/healthz")
def healthz(db: DB):
    db.execute(text("SELECT 1"))
    return {"status": "ok"}
