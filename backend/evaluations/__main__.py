"""Run from backend with python -m evaluations [--simulate 730]."""

import argparse
import json
import sys
from datetime import date

from .harness import disposable
from .simulation import simulate
from .suite import DAY, Results, evaluate


def main():
    args = argparse.ArgumentParser(
        description="Offline synthetic AutoHealth evaluation"
    )
    args.add_argument(
        "--simulate", type=int, metavar="DAYS", help="also replay 35 to 3653 days"
    )
    options = args.parse_args()
    result = Results()
    report = {}
    try:
        with disposable(DAY) as lab:
            report["cases"] = evaluate(lab, result)
        if options.simulate is not None:
            with disposable(date(2026, 1, 15)) as lab:
                report["simulation"] = simulate(lab, result, options.simulate)
    except Exception as exc:  # noqa: BLE001 - no provider payloads or values in reports.
        # Never print credentials, fixtures, raw model payloads or tracebacks.
        result.check("execution", type(exc).__name__, False)
    report.update(result.as_dict())
    print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
