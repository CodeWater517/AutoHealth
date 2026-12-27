"""Calendar replay through the public v1 API. Generated data only."""

from datetime import datetime, timedelta
from math import sqrt
from zoneinfo import ZoneInfo

from app.intelligence.worker import tick

from .harness import ZONE, key, mutation
from .suite import close


def records(day, index):
    """Intermittent measurements, alternate zones, nulls, real zeros and superseded values."""
    zone = ("Asia/Shanghai", "America/New_York", "Europe/Berlin")[index % 3]
    fields = {"date": str(day), "timezone": zone}

    def add(label, kind, name, **values):
        return mutation(f"{day}/{label}", kind, {**fields, "name": name, **values})

    def measure(label, name, n, time="09:00"):
        return add(label, "health", name, measure=name, amount=n, measuredTime=time)

    if index % 11:
        yield measure("weight", "体重", 70 + index % 7)
        if index % 13 == 0:
            yield measure("early", "体重", 110, "05:00")
    if index % 5:
        yield measure("sleep", "睡眠时长", 6 + index % 3)
    if index % 9:
        yield measure("steps", "步数", 0 if index % 10 == 0 else 5000 + index)
    if index % 6:
        yield measure("rhr", "静息心率", 55 + index % 5)
    if index % 7:
        yield measure("hrv", "心率变异性", 35 + index % 7)
    yield add(
        "meal",
        "nutrition",
        "合成膳食",
        amount=600,
        protein=2 * (70 + index % 7) if index % 8 else None,
    )
    if index % 3 == 0:
        yield add(
            "lift",
            "workout",
            "卧推",
            amount=50,
            sets=2,
            reps=5,
            sessionId=key(f"{day}/session"),
        )
    if index % 4 == 0:
        yield add("run", "workout", "跑步", duration=30, distance=5)


def push(api, ops, checkpoint):
    r = api.post("sync", json={**checkpoint, "mutations": ops})
    r.raise_for_status()
    return r.json()


def checkpoint_of(response):
    return {k: response[k] for k in ("cursor", "cursor_key")}


def simulate(lab, result, days):
    if type(days) is not int or not 35 <= days <= 3653:
        raise ValueError("Simulation covers 35–3653 days")
    api = lab.api
    end = lab.today
    start = end - timedelta(days=days - 1)
    ops = [op for i in range(days) for op in records(start + timedelta(days=i), i)]

    def check(name, condition):
        result.check("simulation", name, condition)

    checkpoint = {"cursor": 0}
    retries = 0
    for batch, offset in enumerate(range(0, len(ops), 90)):
        chunk = ops[offset : offset + 90]
        page = push(api, chunk, checkpoint)
        check(
            "apply",
            len(page["results"]) == len(chunk)
            and all(r["status"] == "applied" for r in page["results"]),
        )
        if batch % 5 == 0:
            check("lost-response", push(api, chunk, checkpoint) == page)
            retries += 1
        checkpoint = checkpoint_of(page)
    check("cursor", checkpoint["cursor"] == len(ops))

    # One correction, stale device edit, tombstone and re-pull from another device.
    label = f"{start}/temporary"
    data = {
        "name": "体重",
        "measure": "体重",
        "amount": 200,
        "date": str(start),
        "timezone": ZONE,
    }
    temp = mutation(label, "health", data)
    correction = mutation(label, "health", dict(data, amount=201), version=1)
    stale = dict(correction, op_id=key("stale"), data=dict(data, amount=205))
    deleted = mutation(label, "health", {}, version=2, deleted=True)
    page = push(api, [temp, correction, stale, deleted], checkpoint)
    check(
        "conflict",
        [r["status"] for r in page["results"]]
        == ["applied", "applied", "conflict", "applied"],
    )
    check("conflict-version", page["results"][2]["record"]["data"]["amount"] == 201)
    checkpoint = checkpoint_of(page)
    mirror = {}
    sync = {"cursor": 0}
    pages = 0
    while True:
        page = push(api, [], sync)
        if page["cursor"] <= sync["cursor"] or page["cursor"] > checkpoint["cursor"]:
            raise RuntimeError("Pagination failed to advance")
        pages += 1
        for row in page["changes"]:
            mirror[row["id"]] = row
        sync = checkpoint_of(page)
        if not page["has_more"]:
            break
    check("resync", sync == checkpoint and mirror[temp["id"]]["deleted"])
    snapshot = api.get("export").json()
    check(
        "historic-export",
        snapshot["schema_version"] == 1
        and snapshot["cursor_key"] == sync["cursor_key"]
        and len(snapshot["history"]) == len(ops) + 3
        and all(mirror.get(r["id"]) == r for r in snapshot["records"]),
    )
    check("mirror-count", len(mirror) == len(ops) + 1)
    check("tombstone", api.get("health/" + temp["id"]).status_code == 404)

    # Expected results use the data generator's closed schedule, no application aggregation helpers.
    windows = sorted({7, 30, min(90, days), min(180, days), min(366, days)})
    for width in windows:
        for last in sorted({width - 1, days - 1, (days - 1 + width) // 2}):
            day = start + timedelta(days=last)
            first = last - width + 1
            period = range(first, last + 1)
            expected_kg = 500 * sum(i % 3 == 0 for i in period)
            expected_seconds = 1800 * sum(i % 4 == 0 for i in period)
            weights = [70 + i % 7 for i in range(last - 6, last + 1) if i % 11]
            data = api.get("analytics", params={"days": width, "end": str(day)}).json()
            check(
                "legacy-weight",
                close(data["weight_mean_7d_kg"], sum(weights) / len(weights)),
            )
            check("legacy-lifts", data["volume_kg"] == expected_kg)
            check("legacy-minutes", data["duration_seconds"] == expected_seconds)
            check("legacy-energy", data["nutrition"]["kcal"] == width * 600)
            lab.today = day
            answer = lab.analysis(f"近{width}天每公斤蛋白质、睡眠、步数和卧推训练量")
            metrics = answer["metrics"]
            check(
                "coverage",
                answer["start"] == str(start + timedelta(days=first))
                and metrics["recovery_signals"]["睡眠时长"]["days"]
                == sum(i % 5 != 0 for i in period),
            )
            check(
                "matched-protein",
                metrics["protein_per_kg"]["mean_g_per_kg_day"] == 2
                and metrics["protein_per_kg"]["matched_days"]
                == sum(bool(i % 11 and i % 8) for i in period),
            )
            check(
                "steps",
                metrics["daily_steps"]["total"]
                == sum(5000 + i for i in period if i % 9 and i % 10),
            )
            check(
                "strength",
                metrics["strength_log"]["exercises"]["卧推"]["current"]["volume_kg"]
                == expected_kg,
            )
            # Keep these expected values independent of the application's
            # aggregation helpers, with partial baseline coverage near day 0.
            query = f"近{width}天"
            extra = lab.analysis(query + "睡眠波动和跑步配速")["metrics"]
            sleep = {i: 6 + i % 3 for i in period if i % 5}
            mean = sum(sleep.values()) / len(sleep)
            sd = sqrt(sum((h - mean) ** 2 for h in sleep.values()) / (len(sleep) - 1))
            check("sleep-sd", close(extra["sleep_dispersion"]["sample_sd_hours"], sd))
            pace = extra["running_pace"]["activities"]["跑步"]
            check(
                "paired-pace",
                pace["min_per_km"] == 6
                and pace["matched"] == sum(i % 4 == 0 for i in period),
            )
            grouped = lab.analysis(query + "训练日和休息日的睡眠")["metrics"][
                "training_day_comparison"
            ]
            a = [v for i, v in sleep.items() if i % 3 == 0 or i % 4 == 0]
            b = [v for i, v in sleep.items() if i % 3 and i % 4]
            expected = sum(a) / len(a) - sum(b) / len(b) if a and b else None
            actual = grouped["series"]["睡眠时长"]
            check(
                "daily-groups",
                actual["training"]["days"] == len(a)
                and actual["unlogged"]["days"] == len(b)
                and close(actual["delta"], expected),
            )
            baseline = lab.analysis(query + "步数对比个人基线")["metrics"][
                "personal_baseline"
            ]
            prior = [
                0 if i % 10 == 0 else 5000 + i
                for i in range(max(0, first - 28), first)
                if i % 9
            ]
            data = baseline["series"]["步数"]
            check(
                "baseline-window",
                data["baseline_days"] == len(prior)
                and close(
                    data["baseline_mean"], sum(prior) / len(prior) if prior else None
                ),
            )

    lab.today = end
    check("personal-data-local", not lab.prompts and not lab.embeddings)
    api.post(
        "goals", json={"data": {"goal": "增肌", "adopted_goal": "增肌"}}
    ).raise_for_status()
    check(
        "goal", lab.analysis("我的目标进展")["tools"] == ["goal_review", "strength_log"]
    )
    p = api.post(
        "ai/parse", json={"kind": "plan", "text": "按最近一次卧推记录生成计划"}
    ).json()
    check("preview", p["status"] == "pending" and not api.get("plans").json())
    decision = {"id": p["id"], "accept": True}
    approved = api.post("ai/confirm", json=decision).json()
    check(
        "approve-once",
        approved["status"] == "accepted"
        and api.post("ai/confirm", json=decision).json() == approved
        and len(api.get("plans").json()) == 1,
    )
    lab.today = end + timedelta(days=2)
    lab.answer = '{"name":"卧推","sets":2,"reps":5,"amount":50}'
    trial = api.post(
        "ai/parse", json={"kind": "workout", "text": "卧推50公斤2组每组5次"}
    ).json()
    confirmation = api.post("ai/confirm", json={"id": trial["id"], "accept": True})
    check("second-confirmation", confirmation.is_success)
    lab.today = end + timedelta(days=8)
    (tracking,) = api.get("ai/interventions").json()["interventions"]
    check(
        "closed-window",
        tracking["after"]["volume_kg"] == 500
        and tracking["review"]["phase"] == "complete",
    )
    rel = "ai/interventions/" + approved["record_id"] + "/feedback"
    feedback = {
        "op_id": key("feedback"),
        "base_version": 0,
        "confirmed": True,
        "experience": "too_hard",
    }
    check("feedback", api.post(rel, json=feedback).is_success)
    plan = lab.analysis("计划复盘")["metrics"]["plan_review"]["plans"][0]
    check("next-action", plan["next_action"] == "discuss_barriers")
    lab.answer = '{"actions":["check_load"]}'
    sunday = lab.today + timedelta(days=6 - lab.today.weekday())
    now = datetime.combine(sunday, datetime.min.time(), tzinfo=ZoneInfo(ZONE)).replace(
        hour=20
    )
    check("weekly-once", tick(lab.engine, now) and not tick(lab.engine, now))
    history = api.get("ai/history").json()
    check("weekly-saved", len(history["history"]) == 1 and not history["proposals"])
    check(
        "logout",
        api.post("auth/logout").status_code == 204
        and api.get("export").status_code == 401,
    )
    return {
        "days": days,
        "start": str(start),
        "end": str(end),
        "mutations": len(ops),
        "duplicate_retries": retries,
        "resync_pages": pages,
        "windows": len(windows),
        "follow_up_end": str(sunday),
    }
