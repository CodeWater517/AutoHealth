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


def test_full_casebook_probes_every_tool_and_publication():
    from pathlib import Path

    import evaluations
    from app.intelligence.evidence import PAPERS
    from app.intelligence.skills import SKILLS
    from app.intelligence.tools import TOOLS

    cases = json.loads(Path(evaluations.__file__).with_name("cases.json").read_text())
    assert {k for case in cases for k in case.get("skills", [case["skill"]])} == set(
        SKILLS
    )
    assert {tool for case in cases for tool in case["tools"]} == set(TOOLS)
    assert {pmid for case in cases for pmid in case["pmids"]} == {
        p.pmid for p in PAPERS.values()
    }


def test_wrong_doi_cannot_pass_with_correct_pmid_and_links():
    from evaluations.suite import Results, grade

    result = Results()
    case = {"id": "swapped-doi", "tools": [], "pmids": [2305711]}
    grade(
        result,
        case,
        {
            "tools": [],
            "answer": "结果 [1]",
            "references": [
                {
                    "title": "交叉替换",
                    "pmid": 2305711,
                    "doi": "10.2196/18694",
                    "source": "https://doi.org/10.2196/18694",
                    "pubmed": "https://pubmed.ncbi.nlm.nih.gov/2305711/",
                }
            ],
        },
    )
    assert result.failures == [{"case": "swapped-doi", "section": "citations"}]


def test_grader_validates_date_window_and_skill_independently_from_tools():
    from evaluations.suite import Results, grade

    result = Results()
    case = {
        "id": "misrouted",
        "tools": [],
        "pmids": [],
        "skill": "safety",
        "start": "2026-04-10",
    }
    grade(
        result,
        case,
        {
            "tools": [],
            "skill": "general",
            "start": "2026-04-04",
            "answer": "OK",
            "references": [],
        },
    )
    assert any(f["section"] == "routing" for f in result.failures)


def test_grader_detects_a_missing_secondary_skill():
    from evaluations.suite import Results, grade

    result = Results()
    case = {
        "id": "missing-topic",
        "tools": [],
        "pmids": [],
        "skills": ["nutrition", "protein_density"],
    }
    grade(
        result,
        case,
        {"tools": [], "skills": ["nutrition"], "answer": "OK", "references": []},
    )
    assert result.failures == [{"case": "missing-topic", "section": "routing"}]


def test_wrong_full_text_link_fails_citation_evaluation_even_with_correct_doi():
    from app.intelligence.evidence import PAPERS
    from evaluations.suite import Results, grade

    result = Results()
    reference = PAPERS["sleep"].reference()
    case = {"id": "bad-link", "tools": [], "pmids": [reference["pmid"]]}
    response = {
        "tools": [],
        "answer": "讨论测量 [1]",
        "references": [
            dict(
                reference, original="https://pmc.ncbi.nlm.nih.gov/articles/PMC4504215/"
            )
        ],
    }
    grade(result, case, response)
    assert result.failures == [{"section": "citations", "case": "bad-link"}]


def test_disposable_evaluation_blocks_network_even_if_provider_adapter_is_bypassed(
    monkeypatch,
):
    import socket

    from evaluations.harness import disposable
    from evaluations.suite import DAY

    # The predecessor is a fake, so this regression test can never dial out.
    observed = []

    def prior(*args):
        observed.append("network")
        return []

    monkeypatch.setattr(socket.socket, "connect", prior)
    monkeypatch.setattr(socket, "getaddrinfo", prior)
    with pytest.raises(RuntimeError, match="network"), disposable(DAY) as lab:
        assert lab.analysis("体重")["tools"] == ["weight_trend"]
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as stream:
            with pytest.raises(PermissionError):
                stream.connect(("192.0.2.1", 8000))
            with pytest.raises(PermissionError):
                socket.getaddrinfo("offline.invalid", 443)
    assert observed == []
    assert socket.socket.connect is prior


def test_eval_also_checks_multi_turn_privacy_and_cross_year_pairs_by_independent_formulas():
    from evaluations.harness import disposable
    from evaluations.simulation import simulate
    from evaluations.suite import DAY, Results, evaluate

    result = Results()
    with disposable(DAY) as lab:
        evaluate(lab, result)
    assert result.checks["conversation"] >= 4
    assert not result.failures
    with disposable(DAY) as lab:
        original = lab.analysis

        def wrong_values(text):
            response = original(text)
            metrics = response["metrics"]
            if "training_day_comparison" in metrics:
                metrics["training_day_comparison"]["series"]["睡眠时长"]["delta"] = 999
            if "sleep_dispersion" in metrics:
                metrics["sleep_dispersion"]["sample_sd_hours"] = 999
            if "personal_baseline" in metrics:
                metrics["personal_baseline"]["series"]["步数"]["baseline_days"] = 999
            if "running_pace" in metrics:
                metrics["running_pace"]["activities"]["跑步"]["min_per_km"] = 999
            return response

        lab.analysis = wrong_values
        simulate(lab, result, 70)
    assert {failure["case"] for failure in result.failures} == {
        "daily-groups",
        "sleep-sd",
        "baseline-window",
        "paired-pace",
    }
