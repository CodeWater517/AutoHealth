"""The reviewed catalogue is local and independent of private uploads."""

import pytest

from app.intelligence import gateway, workflow
from app.intelligence.evidence import PAPERS
from evaluations.publications import LINKS


def test_registry_publication_identifiers_are_traceable():
    for key, (pmid, doi) in LINKS.items():
        record = PAPERS[key].reference()
        assert record.get("pmid") == pmid and record.get("doi") == doi
        assert record["source"] == f"https://doi.org/{doi}"
        assert record["pubmed"] == f"https://pubmed.ncbi.nlm.nih.gov/{pmid}/"
        assert record["original"].startswith(
            ("https://pmc.ncbi.nlm.nih.gov/articles/PMC", "https://doi.org/")
        )
        assert record["scope"]


def test_evidence_api_requires_owner_and_filters_to_relevant_methods(client, api):
    r = api.get("ai/evidence", params={"tool": "protein_per_kg"})
    assert r.status_code == 200
    data = r.json()
    assert list(data["methods"]) == ["protein_per_kg"]
    assert set(data["papers"]) == {"protein"}
    assert data["papers"]["protein"]["pmid"] == 28698222
    assert "同日" in data["methods"]["protein_per_kg"]["formula"]
    assert api.get("ai/evidence", params={"tool": "delete"}).status_code == 404
    assert api.get("ai/evidence").headers["Cache-Control"] == "no-store"
    client.headers.pop("Authorization")
    assert client.get("ai/evidence").status_code == 401


def test_publications_not_poisoned_by_uploaded_titles_or_model(api, monkeypatch):
    def deny(*a, **k):
        pytest.fail("looked up private data or sent a request")

    monkeypatch.setattr(gateway, "embed", lambda x: [None] * len(x))
    assert api.post(
        "ai/knowledge",
        json={"title": "伪造研究", "source": "假的 PMID 123", "content": "BMI 公式"},
    ).is_success
    before = api.get("export").json()["intelligence"]
    monkeypatch.setattr(workflow, "load_snapshot", deny)
    monkeypatch.setattr(workflow, "search", deny)
    monkeypatch.setattr(gateway, "generate", deny)
    r = api.post("ai/analysis", json={"text": "BMI 的公式和依据是什么？"})
    assert r.is_success
    data = r.json()
    assert data["tools"] == ["evidence_lookup"]
    assert data["papers"] == ["bmi"]
    assert data["references"][0]["pmid"] == 27340299
    assert "身高" in data["answer"] and "[1]" in data["answer"]
    assert "伪造" not in r.text and "假的 PMID" not in r.text
    assert api.get("export").json()["intelligence"] == before


@pytest.mark.parametrize(
    ("question", "required"),
    [
        ("抗阻训练量有文献吗", {"resistance", "volume"}),
        ("每千克蛋白质的文献", {"protein"}),
        ("给出睡眠时长和 HRV 的 DOI", {"sleep", "heart"}),
        ("腰臀比怎么计算", {"anthropometry"}),
        ("静息能量消耗的公式", {"mifflin"}),
    ],
)
def test_method_lookup_without_records(api, question, required):
    report = api.post("ai/analysis", json={"text": question}).json()
    assert required <= set(report["papers"])
    assert all(str(LINKS[k][0]) in report["answer"] for k in required)


def test_no_silent_replacement_of_unknown_evidence(api):
    report = api.post("ai/analysis", json={"text": "有没有相关文献"}).json()
    assert not report["references"] and "指定" in report["answer"]


def test_all_and_only_analytical_tools_have_reviewed_methods(api):
    from app.intelligence.tools import TOOLS

    body = api.get("ai/evidence").json()
    assert set(body["methods"]) == set(TOOLS) - {"evidence_lookup"}
    assert set(body["papers"]) == set(LINKS)
    for method in body["methods"].values():
        assert method["formula"] and method["limits"] and method["population"]
        assert method["papers"] and set(method["papers"]) <= set(LINKS)


@pytest.mark.parametrize(
    ("q", "expected"),
    [
        ("血氧的依据是什么", ["oximetry"]),
        ("心率的文献", ["pulse"]),
        ("静息心率的依据是什么", ["heart"]),
        ("睡眠时长的依据是什么", ["sleep"]),
    ],
)
def test_citations_match_requested_measure(q, expected, api):
    assert api.post("ai/analysis", json={"text": q}).json()["papers"] == expected


@pytest.mark.parametrize(
    ("text", "papers"),
    [
        ("训练后第二天的睡眠有文献吗", ["activity_sleep"]),
        ("训练日蛋白质的研究依据", ["training_food", "diary"]),
        ("我的体重对比个人基线有依据吗，给我PMID", ["weight"]),
        ("我的睡眠基线的文献，和个人基线有关的", ["sleep_variation"]),
        ("BMI 计算公式", ["bmi"]),
    ],
)
def test_evidence_queries_do_not_imply_personal_observations_or_irrelevant_papers(
    api, text, papers
):
    report = api.post("ai/analysis", json={"text": text}).json()
    assert report["tools"] == ["evidence_lookup"]
    assert report["papers"] == papers
    assert " 的记录" not in report["answer"] and report["start"] not in report["answer"]


def test_status_describes_available_local_capabilities_without_private_content(api):
    from app.intelligence.evidence import EDITION
    from app.intelligence.skills import SKILLS
    from app.intelligence.tools import TOOLS

    report = api.get("ai/status").json()
    assert set(report["agents"]) == {"SuperAgent", "PlanDraftAgent", "PlanReviewAgent"}
    assert set(report["tools"]) == set(TOOLS)
    assert set(report["skills"]) == set(SKILLS)
    assert (
        report["version"] == workflow.VERSION and report["evidence_edition"] == EDITION
    )


def test_full_text_reference_and_article_locator_do_not_depend_on_mutable_results():
    assert (
        PAPERS["diary"].reference()["original"]
        == "https://pmc.ncbi.nlm.nih.gov/articles/PMC4211566/"
    )
    assert PAPERS["pace"].page == 6
    from evaluations.publications import PMC

    assert {r.pmid: r.pmcid for r in PAPERS.values() if r.pmcid} == PMC


def test_checked_in_review_index_covers_every_method_and_exact_source_link():
    from pathlib import Path

    from app.intelligence.evidence import EDITION, METHODS

    root = Path(__file__).resolve().parents[2] / "docs"
    literature = (root / "literature.md").read_text(encoding="utf-8")
    algorithms = (root / "coach-evidence.md").read_text(encoding="utf-8")
    assert EDITION in literature
    for name, paper in PAPERS.items():
        (row,) = [
            line for line in literature.splitlines() if line.startswith(f"| `{name}` |")
        ]
        assert all(
            paper.reference()[k] in row
            for k in ("pubmed", "source", "original", "title")
        )
    for name, method in METHODS.items():
        assert f"`{name}`" in algorithms
        assert method.formula in literature and method.limits in literature
