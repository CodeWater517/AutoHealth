"""End-to-end checks for the offline evaluation CLI and its failure detectors."""

import json
import os
import subprocess
import sys
from datetime import date

import pytest


def test_cli_uses_only_temporary_database_and_exercises_all_dimensions(tmp_path):
    forbidden = tmp_path / "never-create.sqlite"
    env = {
        **os.environ,
        "TEST_DATABASE_URL": f"sqlite:///{forbidden}",
        "DATABASE_URL": f"sqlite:///{forbidden}",
        "AI_MODEL": "must-not-run",
        "AI_API_KEY": "never-print-key",
    }
    run = subprocess.run(
        [sys.executable, "-m", "evaluations", "--simulate", "45"],
        capture_output=True,
        text=True,
        env=env,
        timeout=120,
        check=False,
    )
    assert not forbidden.exists()
    assert run.returncode == 0, run.stdout + run.stderr
    report = json.loads(run.stdout)
    assert report["failures"] == []
    assert report["passed"]
    for section in (
        "routing",
        "accuracy",
        "citations",
        "safety",
        "privacy",
        "confirmation",
        "simulation",
    ):
        assert report["sections"][section]["checks"] >= 3
    assert report["simulation"]["days"] == 45
    assert report["simulation"]["mutations"] > 180
    assert report["simulation"]["duplicate_retries"] >= 1
    assert "never-print-key" not in run.stdout + run.stderr


def test_grader_detects_failed_routes_calculations_reference_and_safety_without_echoing_data():
    from evaluations.suite import Results, grade

    case = {
        "id": "negative-control",
        "tools": ["body_mass_index"],
        "metrics": {"body_mass_index.bmi": 25},
        "pmids": [27340299],
        "forbid": ["确诊"],
    }
    response = {
        "tools": ["different_tool"],
        "metrics": {"body_mass_index": {"bmi": 24}},
        "references": [{"pmid": 123}],
        "answer": "确诊 synthetic_private [2]",
    }
    result = Results()
    grade(result, case, response)
    assert {f["section"] for f in result.failures} == {
        "routing",
        "accuracy",
        "citations",
        "safety",
    }
    assert not result.as_dict()["passed"]
    assert "synthetic_private" not in json.dumps(result.as_dict())


def test_grader_distinguishes_missing_zero_and_false():
    from evaluations.suite import Results, grade

    for expected, actual in (
        (0, None),
        (None, False),
        (0, False),
        (True, 1),
        (None, "absent"),
    ):
        result = Results()
        grade(
            result,
            {"id": "zero", "tools": ["x"], "metrics": {"x.v": expected}, "pmids": []},
            {
                "tools": ["x"],
                "metrics": {"x": {} if actual == "absent" else {"v": actual}},
                "references": [],
                "answer": "记录",
            },
        )
        assert any(f["section"] == "accuracy" for f in result.failures)


@pytest.mark.parametrize("days", [0, -1, 10001])
def test_simulator_rejects_an_unbounded_window_before_access(days):
    from evaluations.simulation import simulate
    from evaluations.suite import Results

    with pytest.raises(ValueError):
        simulate(None, Results(), days)


def test_cross_year_workflow_on_the_configured_test_backend(api, engine):
    from evaluations.harness import sandbox
    from evaluations.simulation import simulate
    from evaluations.suite import Results

    result = Results()
    days = int(os.environ.get("AUTOHEALTH_REPLAY_DAYS", "105"))
    with sandbox(api, engine, date(2024, 3, 20)) as lab:
        simulation = simulate(lab, result, days)
    assert not result.failures, result.failures
    assert simulation["end"] == "2024-03-20"
    assert simulation["start"] < "2024-01-01"
    assert simulation["days"] == days
    assert simulation["windows"] >= 3


def test_empty_evaluation_cannot_pass():
    from evaluations.suite import Results

    assert not Results().as_dict()["passed"]
