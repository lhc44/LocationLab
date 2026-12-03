#!/usr/bin/env python3
"""Check a LocationLab v1 diagnostic export in a shell or a CI job."""
import argparse
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("report", type=Path)
    parser.add_argument("--source", choices=("probe", "app", "all"), default="probe")
    args = parser.parse_args()
    try:
        report = json.loads(args.report.read_text(encoding="utf-8"))
        if report["schemaVersion"] != 1:
            raise ValueError("Unsupported diagnostic format")
        checks = [rule for rule in report["assertions"] if args.source in ("all", rule["source"])]
        status = [rule["status"] for rule in checks]
        if any(value not in {"通过", "失败", "未观测", "未完成"} for value in status):
            raise ValueError("Unsupported assertion status")
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(2, f"Cannot read diagnostic export: {error}\n")
    for rule in checks:
        print(f'{rule["source"]} {rule["fenceId"]} {rule["event"]}  '
              f'expected={rule["expected"]} observed={rule["observed"]}  {rule["status"]}')
    if "失败" in status:
        return 1
    if not status or any(value != "通过" for value in status):
        print("No complete set of selected observations")
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
