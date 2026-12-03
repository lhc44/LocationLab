#!/usr/bin/env python3
"""Check LocationLab scenario shape, event timing, and fence references."""
import argparse
import json
from pathlib import Path
import sys


def ordered_events(data):
    times = [event["atMs"] for event in data["events"]]
    if any(earlier >= later for earlier, later in zip(times, times[1:])):
        raise ValueError("Event times must increase strictly.")
    fence = data.get("geofence")
    for assertion in data.get("assertions", []):
        if not fence or assertion["fenceId"] != fence["id"]:
            raise ValueError("Every assertion must reference the declared geofence.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", type=Path, nargs="+")
    paths = parser.parse_args().scenario
    try:
        from jsonschema import Draft202012Validator
    except ImportError:
        print("Install the JSON Schema runtime with python3 -m pip install jsonschema", file=sys.stderr)
        return 2
    schema_file = Path(__file__).resolve().parents[1] / "docs" / "locationlab-scenario.schema.json"
    schema = json.loads(schema_file.read_text(encoding="utf-8"))
    validator = Draft202012Validator(schema)
    valid = True
    for path in paths:
        try:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
            for error in validator.iter_errors(data):
                where = ".".join(map(str, error.absolute_path)) or "root"
                raise ValueError(f"{where} {error.message}")
            ordered_events(data)
            print(f"OK {path}")
        except (ValueError, OSError) as error:
            print(f"{path} {error}", file=sys.stderr)
            valid = False
    return 0 if valid else 1


if __name__ == "__main__":
    sys.exit(main())
