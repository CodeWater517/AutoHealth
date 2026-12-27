"""Allow accounts registered with a single-use invitation."""

import sqlalchemy as sa

from alembic import op

revision = "0003"
down_revision = "0002"


def upgrade():
    with op.batch_alter_table("users") as batch:
        batch.drop_constraint("single_account", type_="check")
    op.create_table(
        "invitations",
        sa.Column("code_hash", sa.String(64), primary_key=True),
        sa.Column("expires", sa.BigInteger(), nullable=False),
    )


def downgrade():
    if op.get_bind().scalar(sa.text("SELECT count(*) FROM users WHERE id <> 1")):
        raise RuntimeError("Cannot downgrade with registered accounts")
    with op.batch_alter_table("users") as batch:
        batch.create_check_constraint("single_account", "id = 1")
    op.drop_table("invitations")
