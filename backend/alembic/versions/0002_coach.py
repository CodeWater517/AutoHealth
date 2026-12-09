"""Private coach traces, proposal state and reference material."""

import sqlalchemy as sa

from alembic import op

revision = "0002"
down_revision = "0001"


def upgrade():
    op.create_table(
        "coach_items",
        sa.Column("id", sa.String(), primary_key=True),
        sa.Column("user_id", sa.Integer(), sa.ForeignKey("users.id"), nullable=False),
        sa.Column("category", sa.String(), nullable=False),
        sa.Column("created", sa.DateTime(timezone=True), nullable=False),
        sa.Column("content", sa.JSON(), nullable=False),
        sa.Column("keywords", sa.Text()),
        sa.Column("embedding", sa.JSON()),
    )
    for name in ("category", "user_id"):
        op.create_index("ix_coach_items_" + name, "coach_items", [name])


def downgrade():
    op.drop_table("coach_items")
