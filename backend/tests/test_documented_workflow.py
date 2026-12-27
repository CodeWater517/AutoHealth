"""Keep the public examples executable against the compiled v1 routes."""

import json
import re
from pathlib import Path

from evaluations.harness import disposable
from evaluations.suite import DAY

DOCS = Path(__file__).resolve().parents[2] / "docs"


def test_architecture_examples_run_as_an_offline_owner():
    manual = (DOCS / "backend-architecture.md").read_text(encoding="utf-8")
    blocks = re.findall(r"^```jsonl?\n(.*?)^```", manual, re.MULTILINE | re.DOTALL)
    analysis, entries, confirmation, feedback = [
        [json.loads(line) for line in block.splitlines()] for block in blocks
    ]
    with disposable(DAY) as lab:
        api = lab.api
        result = api.post("ai/analysis", json=analysis[0]).json()
        assert result["tools"] == ["training_day_comparison"]
        assert result["start"] == "2026-01-11" and result["end"] == "2026-04-10"
        assert api.get("ai/evidence?tool=running_pace").is_success
        assert api.get("ai/evidence?tool=resting_energy").is_success
        for index, body in enumerate(entries):
            preview = api.post("ai/parse", json=body)
            assert preview.is_success, body["kind"]
            assert preview.json()["status"] == "pending"
            assert api.post("sync", json={}).json()["cursor"] == index
            accepted = api.post(
                "ai/confirm", json={**confirmation[0], "id": preview.json()["id"]}
            )
            assert accepted.is_success, body["kind"]
        identifier = accepted.json()["record_id"]
        assert api.post(
            f"ai/interventions/{identifier}/feedback", json=feedback[0]
        ).is_success
        assert api.post("sync", json={}).json()["cursor"] == 4
        report = lab.analysis("计划回顾")
        (plan,) = report["metrics"]["plan_review"]["plans"]
        assert plan["next_action"] == "discuss_barriers"
        assert not lab.prompts and not lab.embeddings


def test_documented_backend_paths_and_evaluation_report():
    from app.main import app
    from evaluations import __file__ as package

    manual = (DOCS / "backend-architecture.md").read_text(encoding="utf-8")
    registered = {
        (method, uri) for uri, op in app.openapi()["paths"].items() for method in op
    }
    for verb, path in re.findall(r"`(POST|GET) (/ai/[^` ?]+)`", manual):
        assert (verb.lower(), "/api/v1" + path) in registered
    report = json.loads((DOCS / "agent-evaluation.json").read_text())
    cases = json.loads(Path(package).with_name("cases.json").read_text())
    assert report["cases"] == len(cases) == report["sections"]["routing"]["checks"]
    assert report["sections"]["accuracy"]["checks"] == sum(
        len(case.get("metrics", {})) for case in cases
    )
    assert report["passed"] is True and not report["failures"]
    assert all(not group["failed"] for group in report["sections"].values())
    assert report["simulation"]["days"] == 3653
