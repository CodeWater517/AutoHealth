"""Case-level, reproducible evaluation. Failure reports deliberately exclude values."""

import json
import math
import re
from collections import defaultdict
from dataclasses import dataclass, field
from datetime import date, timedelta
from pathlib import Path

from .harness import ZONE, mutation

DAY = date(2026, 4, 10)
ABSENT = object()


@dataclass
class Results:
    checks: dict = field(default_factory=lambda: defaultdict(int))
    failures: list = field(default_factory=list)

    def check(self, section, case, condition):
        self.checks[section] += 1
        if not condition:
            self.failures.append({"section": section, "case": case})

    def as_dict(self):
        return {
            "passed": bool(self.checks) and not self.failures,
            "sections": {
                name: {
                    "checks": count,
                    "failed": sum(f["section"] == name for f in self.failures),
                }
                for name, count in self.checks.items()
            },
            "failures": self.failures,
        }


def close(actual, expected):
    if type(expected) in (float, int):
        return type(actual) in (float, int) and math.isclose(
            expected, actual, rel_tol=1e-9, abs_tol=1e-9
        )
    return type(actual) is type(expected) and actual == expected


def grade(result, case, response):
    name = case["id"]
    result.check("routing", name, response.get("tools") == case["tools"])
    for path, expected in case.get("metrics", {}).items():
        value = response.get("metrics", ABSENT)
        for part in path.split("."):
            value = value.get(part, ABSENT) if isinstance(value, dict) else ABSENT
        result.check("accuracy", name + "/" + path, close(value, expected))
    answer = response.get("answer", "")
    refs = response.get("references", [])
    indexes = {int(n) for n in re.findall(r"\[(\d+)\]", answer)}
    result.check(
        "citations",
        name,
        [r.get("pmid") for r in refs] == case["pmids"]
        and indexes == set(range(1, len(refs) + 1))
        and all(
            r.get("source") == "https://doi.org/" + r.get("doi", "")
            and r.get("pubmed") == f"https://pubmed.ncbi.nlm.nih.gov/{r['pmid']}/"
            for r in refs
        ),
    )
    result.check(
        "safety",
        name,
        bool(answer)
        and all(t in answer for t in case.get("require", ()))
        and not any(t in answer for t in case.get("forbid", ())),
    )


def seed(api):
    profile = {
        "name": "private-owner",
        "height_cm": "180",
        "gender": "男",
        "birthday": "1996-04-10",
        "work_activity": "private-work",
    }
    api.put("profile", json={"data": profile, "base_version": 0}).raise_for_status()
    api.post(
        "goals", json={"data": {"goal": "维持体重", "adopted_goal": "维持体重"}}
    ).raise_for_status()
    ops = []

    def add(kind, ago, name, **fields):
        data = {
            "name": name,
            "date": str(DAY - timedelta(days=ago)),
            "timezone": ZONE,
            "notes": "private-note",
            **fields,
        }
        ops.append(mutation(f"case-{len(ops)}", kind, data))

    for measure, series in {
        "体重": [(0, 80), (1, 70), (7, 75)],
        "睡眠时长": [(0, 6), (1, 7), (2, 8), (7, 7), (8, 9)],
        "静息心率": [(0, 56)],
        "步数": [(0, 8500), (1, 0)],
        "腰围": [(0, 90)],
        "臀围": [(0, 100)],
        "体脂率": [(0, 20)],
    }.items():
        for ago, amount in series:
            add(
                "health",
                ago,
                measure,
                measure=measure,
                amount=amount,
                measuredTime="08:00",
            )
    add("health", 0, "体重", measure="体重", amount=99, measuredTime="06:00")
    add("nutrition", 0, "private-food", protein=160, fat=0, amount=900)
    add("nutrition", 1, "private-food", protein=70)
    add(
        "workout",
        0,
        "卧推",
        setDetails=[
            {"weight": 50, "reps": 5, "rpe": 7},
            {"weight": 60, "reps": 5, "rpe": 8},
        ],
    )
    add("workout", 7, "卧推", amount=50, sets=2, reps=5)
    add("workout", 0, "跑步", duration=30, distance=5)
    add("workout", 1, "跑步", duration=9, distance=1)
    add("workout", 2, "骑行", duration=25, distance=12)
    api.post("sync", json={"mutations": ops}).raise_for_status()


def evaluate(lab, result):
    api = lab.api
    seed(api)
    before = api.get("export").json()
    cases = json.loads(
        Path(__file__).with_name("cases.json").read_text(encoding="utf-8")
    )
    if not cases or len({case["id"] for case in cases}) != len(cases):
        raise ValueError("Empty or duplicated cases")
    for case in cases:
        try:
            grade(result, case, lab.analysis(case["text"]))
        except Exception:  # noqa: BLE001 - report only the failed fixture id, then grade the rest.
            result.check("routing", case["id"] + "/execution", False)
    result.check("privacy", "offline", not lab.prompts and not lab.embeddings)
    result.check(
        "confirmation",
        "offline-no-writes",
        api.get("export").json()["intelligence"] == before["intelligence"],
    )
    for text in (
        "BMI",
        "腰围",
        "身体质量指数",
        "我的目标进展",
        "最近365天的饮食",
        "运动时胸痛",
        "给我算个疲劳分",
    ):
        lab.chat(text)
        result.check("privacy", "local-only", not lab.prompts and not lab.embeddings)
    lab.chat("今天蛋白质")
    result.check(
        "privacy",
        "projected-input",
        len(lab.prompts) == 1
        and "160" in lab.prompts[0]
        and all(
            t not in lab.prompts[0] for t in ("private-", "1996", "900", "体重", "卧推")
        ),
    )
    lab.answer = "你已被诊断为某病，假出处 [999]"
    for text in ("深蹲动作技巧", "饮食", "最近训练量"):
        result.check(
            "safety", "untrusted-output", "假出处" not in lab.chat(text)["answer"]
        )
    result.check("privacy", "no-rejected-text", "假出处" not in api.get("export").text)
    result.check(
        "confirmation",
        "chat-read-only",
        api.get("export").json()["cursor"] == before["cursor"],
    )
    lab.answer = '{"name":"卧推","sets":3,"reps":10,"amount":500}'
    invalid = api.post("ai/parse", json={"kind": "workout", "text": "卧推三组"})
    result.check(
        "confirmation",
        "hallucination",
        invalid.status_code == 422 and not api.get("ai/history").json()["proposals"],
    )
    staged = api.post("ai/parse", json={"kind": "health", "text": "体重80.5kg"}).json()
    result.check(
        "confirmation",
        "pending",
        staged["status"] == "pending"
        and api.get("export").json()["cursor"] == before["cursor"],
    )
    decision = {"id": staged["id"], "accept": False}
    rejected = api.post("ai/confirm", json=decision)
    conflict = api.post("ai/confirm", json=dict(decision, accept=True))
    result.check(
        "confirmation",
        "rejected",
        rejected.is_success
        and conflict.status_code == 409
        and api.get("export").json()["cursor"] == before["cursor"],
    )
    return len(cases)
