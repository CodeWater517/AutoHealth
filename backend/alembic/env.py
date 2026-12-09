from alembic import context
from app import models  # noqa: F401
from app.db import Base, get_engine

try:
    from app.intelligence import models as intelligence_models  # noqa: F401
except ModuleNotFoundError as exc:
    if exc.name != "app.intelligence":
        raise

engine = get_engine()
if context.is_offline_mode():
    context.configure(
        dialect_name=engine.dialect.name,
        target_metadata=Base.metadata,
        literal_binds=True,
    )
    with context.begin_transaction():
        context.run_migrations()
else:
    with engine.connect() as connection:
        context.configure(connection=connection, target_metadata=Base.metadata)
        with context.begin_transaction():
            context.run_migrations()
