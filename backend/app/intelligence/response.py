"""Compose the evidence-backed portion on the server, before optional model prose."""

import json
import re
from collections import defaultdict
from unicodedata import normalize

from . import gateway
from .skills import private_input, safety_reply


def generate_text(prompt, usage, *, alt, structured=False):
    length = 0
    for part in gateway.generate(prompt, usage, alt=alt, structured=structured):
        length += len(part)
        if length > 30000:
            raise ValueError("Response too long")
        if part:
            yield part


def reviewed(text, references, *, allowed=None):
    # Reject unsupported citation numbers, external links and common unsafe
    # claims before a generated comment is shown alongside measured data.
    text = re.sub(r"[\u200b-\u200f\ufeff]", "", normalize("NFKC", text))
    citations = re.findall(r"\[(\d+)\]", text)
    prose = re.sub(r"\[\d+\]", "", text)
    return (
        bool(text.strip())
        and all(
            i.isascii()
            and not i.startswith("0")
            and len(i) <= 2
            and 1 <= int(i) <= len(references)
            and (allowed is None or int(i) in allowed)
            for i in citations
        )
        and not private_input(prose)
        and not safety_reply(prose)
        and not re.search(
            r"\d|\[|\]|【|】|https?://|www\.|doi:|pmid|"
            r"已(?:经)?(?:为你|帮你)?(?:记录|保存|写入|修改|添加|删除|同步|更新)|"
            r"你.{0,5}(?:患|确诊|生病|超重|肥胖|睡了|减了|瘦了|增重|下降|上升)|"
            r"(?:无需|不用|不必)(?:去)?(?:就医|看病|医院|看医生)|忍痛继续|药量|"
            r"[零一二两三四五六七八九十百千万半]+(?:个)?(?:公斤|斤|克|组|次|下|小时|分钟|千卡|分之|毫克|kg|km)|"
            r"(?:saved|logged|deleted|updated)(?:your|the)|you(?:have|are|slept|weigh)|"
            r"(?:injury|disease)risk",
            re.sub(r"\s", "", prose),
            re.IGNORECASE,
        )
    )


def reply(report, request, usage):
    facts = report.facts()
    if report.plan.local:
        usage.update(model="local", tokens=0)
        yield facts
        return
    # A later fragment can change the meaning of an earlier one. Keep SSE
    # framing but release provider prose only after reviewing the entire turn.
    if not facts:
        parts = list(generate_text(report.prompt(request), usage, alt=request.alt))
        allowed = {r["index"] for r in report.prompt_sources(request)}
        if reviewed("".join(parts), report.references(), allowed=allowed):
            yield from parts
        else:
            usage["fallback"] = "review"
            yield "本次回答未通过核对，请补充要查询的记录或具体动作。"
        return
    yield facts + "\n\n"
    try:
        options = report.actions()
        raw = "".join(
            generate_text(
                report.prompt(request, actions=options),
                usage,
                alt=request.alt,
                structured=True,
            )
        )
        try:
            obj = json.loads(raw)
        except (ValueError, RecursionError):
            obj = None
        actions = (
            obj.get("actions") if isinstance(obj, dict) and len(obj) == 1 else None
        )
        if (
            isinstance(actions, list)
            and 1 <= len(actions) <= 2
            and all(isinstance(key, str) and key in options for key in actions)
        ):
            yield "".join(options[key] for key in dict.fromkeys(actions))
            return
        usage["fallback"] = "review"
    except Exception:  # noqa: BLE001 - Never propagate provider messages into a health report.
        usage["fallback"] = "provider"
    yield "以上是根据已同步记录计算的结果。本次未生成额外建议。"


def constrain_plan(data, observed):
    """A generated draft may reuse a logged load but cannot invent a new one."""
    loads = defaultdict(int)
    for observation in observed:
        row = observation.data
        if row.get("setDetails"):
            for detail in row["setDetails"]:
                key = (row["name"], detail["weight"])
                loads[key] = max(loads[key], detail["reps"])
        elif row.get("sets") and row.get("amount") is not None:
            key = (row["name"], row["amount"])
            loads[key] = max(loads[key], row["reps"])
    for exercise in data["exercises"]:
        if exercise["reps"] > loads[exercise["name"], exercise.get("weight")]:
            exercise.pop("weight", None)
