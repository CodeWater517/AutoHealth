"""Check rendered service boundaries without a running Docker daemon."""
import json
import os
import subprocess
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]


def render(*args):
    result = subprocess.run(
        ["docker", "compose", "--env-file", "/dev/null", "-f", str(ROOT / "compose.yaml"),
         *args, "config", "--format", "json"],
        env=dict(os.environ, POSTGRES_PASSWORD="test", DB_PASSWORD="test",
                 DOMAIN="example.org", ADMIN_PASSWORD="sensitive"),
        capture_output=True, text=True)
    if result.returncode:
        raise AssertionError(result.stderr)
    return json.loads(result.stdout)["services"]


class BoundaryTests(unittest.TestCase):
    def test_photo_recognition_needs_its_own_opt_in(self):
        with patch.dict(os.environ, INSTALL_AI="true", AI_PHOTO_ENABLED=""):
            self.assertEqual(render()["api"]["environment"]["AI_PHOTO_ENABLED"], "false")
        with patch.dict(os.environ, AI_PHOTO_ENABLED="true"):
            self.assertEqual(render()["api"]["environment"]["AI_PHOTO_ENABLED"], "true")

    def test_internal_services_publish_nothing(self):
        services = render()
        self.assertEqual(set(services), {"api", "db"})
        for service in services.values():
            self.assertFalse(service.get("ports"))
            self.assertNotIn("sensitive", str(service))
            self.assertTrue(service["healthcheck"])
            self.assertTrue(service["mem_limit"])
            self.assertTrue(service["logging"]["options"]["max-file"])

    def test_ip_gateway_only_publishes_tcp_443(self):
        config = json.loads(subprocess.check_output(
            ["docker", "compose", "--env-file", "/dev/null", "-f", str(ROOT / "compose.ip.yaml"),
             "config", "--format", "json"],
            env=dict(os.environ, PUBLIC_IP="192.0.2.1"), text=True))
        self.assertEqual(set(config["services"]), {"gateway"})
        service = config["services"]["gateway"]
        self.assertEqual([(p["published"], p["target"], p["protocol"]) for p in service["ports"]],
                         [("443", 443, "tcp")])
        self.assertEqual(set(service["networks"]), {"edge"})
        self.assertEqual(config["networks"]["edge"]["name"], "autohealth_edge")
        self.assertEqual(set(service["environment"]), {"PUBLIC_IP"})

    def test_worker_is_opt_in_and_unpublished(self):
        services = render("--profile", "worker")
        self.assertIn("worker", services)
        worker = services["worker"]
        self.assertFalse(worker.get("ports"))
        self.assertTrue(worker["read_only"])
        self.assertNotIn("sensitive", str(worker))
        self.assertEqual(worker["environment"]["DATABASE_URL"], services["api"]["environment"]["DATABASE_URL"])

    def test_only_proxy_binds_http_and_https(self):
        services = render("--profile", "public")
        self.assertEqual({n for n, s in services.items() if s.get("ports")}, {"caddy"})
        self.assertEqual({p["published"] for p in services["caddy"]["ports"]}, {"80","443"})
        self.assertFalse(set(services["db"]["networks"]) & set(services["caddy"]["networks"]))


if __name__ == "__main__":
    unittest.main()
