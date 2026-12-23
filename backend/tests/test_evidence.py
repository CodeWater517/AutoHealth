"""The reviewed catalogue is local and independent of private uploads."""

import pytest

from app.intelligence import gateway, workflow
from app.intelligence.evidence import PAPERS

LINKS = {
    "activity_sleep": (33571893, "10.1016/j.smrv.2021.101426"),
    "training_food": (23114732, "10.1123/ijsnem.23.3.210"),
    "pulse": (32552580, "10.1080/02640414.2020.1767348"),
    "oximetry": (26179876, "10.1186/s13054-015-0984-8"),
    "steps": (32897239, "10.2196/18694"),
    "bmi": (27340299, "10.1097/NT.0000000000000092"),
    "impedance": (15556267, "10.1016/j.clnu.2004.09.012"),
    "volume": (19130641, "10.1519/JSC.0b013e31818efdfe"),
    "resistance": (41843416, "10.1249/MSS.0000000000003897"),
    "activity": (33239350, "10.1136/bjsports-2020-102955"),
    "diary": (25372176, "10.1590/S0034-8910.2014048005154"),
    "protein": (28698222, "10.1136/bjsports-2017-097608"),
    "sleep": (26039963, "10.5665/sleep.4716"),
    "heart": (24578692, "10.3389/fphys.2014.00073"),
    "weight": (24504358, "10.1159/000356147"),
    "anthropometry": (35743690, "10.3390/jpm12060906"),
    "mifflin": (2305711, "10.1093/ajcn/51.2.241"),
    "sleep_variation": (38831959, "10.2147/NSS.S452033"),
    "pace": (42467613, "10.1371/journal.pone.0352808"),
    "effort": (27531969, "10.1519/SSC.0000000000000218"),
    "monitoring": (26479070, "10.1037/bul0000025"),
}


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
