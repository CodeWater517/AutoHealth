"""Local-only demo. Never inherit a database or model provider from the shell."""

import ipaddress
import os
import random
import secrets
import sys
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4
from zoneinfo import ZoneInfo

os.umask(0o077)
home = Path.home() / "Library/Application Support/AutoHealth/Preview"
backend = Path(__file__).resolve().parents[2] / "backend"
os.chdir(backend)
sys.path.insert(0, str(backend))
for key in list(os.environ):
    if key.startswith(("AI_", "ADMIN_", "TEST_DATABASE_")):
        del os.environ[key]
os.environ["APP_ENV"] = "development"
os.environ["DATABASE_URL"] = f"sqlite:///{home}/demo.sqlite3"


def certificates():
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec

    raw = home / "res/raw"
    xml = home / "res/xml"
    raw.mkdir(parents=True, exist_ok=True)
    xml.mkdir(parents=True, exist_ok=True)
    root = raw / "preview_ca.pem"
    key = home / "server.key"
    cert = home / "server.pem"
    if not (root.exists() and key.exists() and cert.exists()):
        now = datetime.now(UTC)
        ca = ec.generate_private_key(ec.SECP256R1())
        leaf = ec.generate_private_key(ec.SECP256R1())
        pem = serialization.Encoding.PEM
        name = x509.Name(
            [x509.NameAttribute(x509.NameOID.COMMON_NAME, "AutoHealth Preview")]
        )

        def builder(subject, public, is_ca):
            return (
                x509.CertificateBuilder()
                .subject_name(subject)
                .issuer_name(name)
                .public_key(public)
                .serial_number(x509.random_serial_number())
                .not_valid_before(now - timedelta(days=1))
                .not_valid_after(now + timedelta(days=3650))
                .add_extension(x509.BasicConstraints(ca=is_ca, path_length=None), True)
            )

        ca_cert = builder(name, ca.public_key(), True).sign(ca, hashes.SHA256())
        local = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "127.0.0.1")])
        server = (
            builder(local, leaf.public_key(), False)
            .add_extension(
                x509.SubjectAlternativeName(
                    [x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]
                ),
                False,
            )
            .add_extension(
                x509.ExtendedKeyUsage([x509.ExtendedKeyUsageOID.SERVER_AUTH]), False
            )
            .sign(ca, hashes.SHA256())
        )
        key.write_bytes(
            leaf.private_bytes(
                pem, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
            )
        )
        cert.write_bytes(server.public_bytes(pem))
        root.write_bytes(ca_cert.public_bytes(pem))
    (xml / "preview_network.xml").write_text("""<network-security-config>
  <domain-config cleartextTrafficPermitted="false">
    <domain includeSubdomains="false">127.0.0.1</domain>
    <trust-anchors><certificates src="@raw/preview_ca"/></trust-anchors>
  </domain-config>
</network-security-config>
""")


def seed(db, user):
    from app.schemas import SINGLETONS, Mutation
    from app.store import apply, lock_user

    lock_user(db, user)
    if user.change_cursor:
        return

    def put(kind, **data):
        if kind not in SINGLETONS:
            data.update(date=day, timezone="Asia/Shanghai", source="模拟记录")
        apply(
            db,
            user,
            Mutation(
                kind=kind,
                id=SINGLETONS.get(kind, str(uuid4())),
                op_id=str(uuid4()),
                base_version=0,
                data=data,
            ),
        )

    put(
        "profile",
        name="小安 · 体验账号",
        height_cm="175",
        gender="男",
        birthday="1995-06-15",
        work_activity="久坐",
    )
    put("goal", goal="体能提升")
    rng = random.Random(35)
    today = datetime.now(ZoneInfo("Asia/Shanghai")).date()
    for i in range(90):
        day = (today - timedelta(days=89 - i)).isoformat()
        for label, value in [
            ("体重", round(76 - i * 0.025 + rng.uniform(-0.4, 0.4), 1)),
            ("体脂率", round(21 - i * 0.015 + rng.uniform(-0.3, 0.3), 1)),
            ("静息心率", rng.randint(56, 66)),
            ("睡眠时长", round(rng.uniform(6, 8.8), 1)),
            ("步数", rng.randint(4200, 12500)),
            ("心率变异性", rng.randint(41, 67)),
        ]:
            put("health", name=label, measure=label, amount=value)
        if i % 7 in (1, 3, 5):
            session = str(uuid4())
            for move, base in [("杠铃卧推", 40), ("坐姿划船", 35), ("杠铃深蹲", 50)]:
                weight = base + i // 21 * 2.5
                put(
                    "workout",
                    name=move,
                    sessionId=session,
                    amount=weight,
                    sets=3,
                    reps=10,
                    setDetails=[
                        {"weight": weight, "reps": 10, "rpe": rng.randint(6, 8)}
                        for _ in range(3)
                    ],
                )
        elif i % 7 == 0:
            put("workout", name="跑步", duration=rng.randint(25, 35), distance=5)
        for meal, names, kcal, protein in [
            ("早餐", ["燕麦牛奶和鸡蛋", "全麦三明治"], 460, 22),
            ("午餐", ["鸡腿杂粮饭", "牛肉面配豆腐"], 750, 40),
            ("晚餐", ["三文鱼和土豆", "番茄牛腩饭"], 680, 39),
        ]:
            fat = rng.randint(14, 22)
            energy = kcal + rng.randint(-50, 50)
            put(
                "nutrition",
                name=rng.choice(names),
                meal=meal,
                protein=protein,
                amount=energy,
                fat=fat,
                carbs=round((energy - 4 * protein - 9 * fat) / 4, 1),
            )
    db.commit()


def prepare():
    from alembic import command
    from alembic.config import Config
    from app.bootstrap import bootstrap
    from app.db import get_engine
    from app.models import User
    from sqlalchemy.orm import Session

    certificates()
    password = home / "demo.password"
    if not password.exists():
        password.write_text(secrets.token_hex(16))
    command.upgrade(Config(str(backend / "alembic.ini")), "head")
    with Session(get_engine()) as db:
        bootstrap(db, "demo", password.read_text())
        seed(db, db.get(User, 1))


if __name__ == "__main__":
    prepare()
    if "--prepare" not in sys.argv:
        import uvicorn

        uvicorn.run(
            "app.main:app",
            host="127.0.0.1",
            port=18443,
            access_log=False,
            ssl_keyfile=str(home / "server.key"),
            ssl_certfile=str(home / "server.pem"),
        )
