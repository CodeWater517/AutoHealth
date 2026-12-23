"""Exercise the IP gateway with a disposable CA, isolated API and simulated Android requests."""
import http.client
import json
import os
import ssl
import subprocess
import tempfile
import time
import uuid
from pathlib import Path


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def test_gateway(directory):
    network = "ah-ip-test-" + uuid.uuid4().hex[:12]
    caddy = os.environ.get("CADDY_IMAGE", "caddy:2-alpine")
    api = os.environ.get("TEST_API_IMAGE", "autohealth-api:v1.2.0")
    source = (Path(__file__).resolve().parents[1] / "Caddyfile.ip").read_text()
    config = directory / "Caddyfile"
    config.write_text(source[:source.index("\ttls {")] + "\ttls internal\n" + source[source.index("\theader {"):])
    docker("network", "create", network)
    containers = []
    try:
        credentials = dict(username="test", password=uuid.uuid4().hex)
        containers.append(docker(
            "run", "-d", "--rm", "--network", network, "--network-alias", "api",
            "-e", "DATABASE_URL=sqlite:////tmp/isolated.db", "-e", "ADMIN_USERNAME=test",
            "-e", "ADMIN_PASSWORD=" + credentials["password"], api, "sh", "-ec",
            "alembic upgrade head && python -m app.bootstrap && exec uvicorn app.main:app --host 0.0.0.0 --no-access-log"))
        gateway = docker(
            "run", "-d", "--rm", "--network", network, "-p", "127.0.0.1::443",
            "-e", "PUBLIC_IP=127.0.0.1", "-v", str(config) + ":/etc/caddy/Caddyfile:ro", caddy)
        containers.append(gateway)
        port = int(docker("port", gateway, "443/tcp").rsplit(":", 1)[1])
        ca = "/data/caddy/pki/authorities/local/root.crt"
        for _ in range(40):
            if subprocess.run(["docker", "exec", gateway, "test", "-f", ca]).returncode == 0:
                break
            time.sleep(.25)
        context = ssl.create_default_context(cadata=docker("exec", gateway, "cat", ca) + "\n")
        token = None

        def request(path, body=None, expected=200):
            conn = http.client.HTTPSConnection("127.0.0.1", port, context=context, timeout=5)
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + token
            try:
                conn.request("GET" if body is None else "POST", path,
                             None if body is None else json.dumps(body), headers)
                response = conn.getresponse()
                data = response.read()
                assert response.status == expected, (path, response.status)
                return json.loads(data) if data and expected == 200 else None
            finally:
                conn.close()

        for _ in range(50):
            try:
                if request("/healthz") == {"status": "ok"}:
                    break
            except (AssertionError, OSError):
                time.sleep(.2)
        assert request("/healthz") == {"status": "ok"}
        request("/docs", expected=404)
        request("/api/v1/export", expected=401)
        token = request("/api/v1/auth/login", credentials)["access_token"]
        mutation = dict(id=str(uuid.uuid4()), op_id=str(uuid.uuid4()), base_version=0,
                        kind="health", deleted=False, data=dict(date="2026-01-01", measure="体重",
                        name="体重", amount=70, timezone="Asia/Shanghai"))
        batch = dict(cursor=0, mutations=[mutation])
        request("/api/v1/sync", batch)  # Simulate a lost server acknowledgement.
        page = request("/api/v1/sync", batch)
        assert page["results"][0]["status"] == "applied"
        assert page["cursor"] == 1 and len(page["changes"]) == 1
        page2 = request("/api/v1/sync", dict(cursor=0, mutations=[]))
        assert page2["changes"][0]["id"] == mutation["id"]
        assert len(request("/api/v1/export")["records"]) == 1
        request("/api/v1/auth/logout", {}, 204)
        request("/api/v1/export", expected=401)
        print("PASS: validated IP TLS, routes, auth, upload, retry, second client pull, export, logout")
    finally:
        for cid in reversed(containers):
            docker("rm", "-f", "-v", cid)
        docker("network", "rm", network)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        test_gateway(Path(tmp))
