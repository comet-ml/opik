#!/usr/bin/env python3
"""Writes backend-test-durations.tsv from the job logs of a green Backend Tests run.

discover-backend-tests.sh balances the integration groups with these durations. Run it again when the groups drift:

    .github/scripts/update-backend-test-durations.py            # last green run on main
    .github/scripts/update-backend-test-durations.py --run 123  # a given run
"""

import argparse
import json
import pathlib
import re
import subprocess

REPO_ROOT = pathlib.Path(__file__).resolve().parents[2]
TEST_DIR = REPO_ROOT / "apps/opik-backend/src/test/java"
OUTPUT = pathlib.Path(__file__).resolve().parent / "backend-test-durations.tsv"
ROW = re.compile(r"Tests run: \d+,.*Time elapsed: ([\d.,]+) s -- in (.+?)\s*$")
ANSI = re.compile(r"\x1b\[[0-9;]*m")


def gh(*args):
    return subprocess.run(["gh", *args], check=True, capture_output=True, text=True, cwd=REPO_ROOT).stdout


def last_green_run():
    runs = gh("run", "list", "--workflow", "backend_tests.yml", "--branch", "main", "--status", "success",
              "--limit", "1", "--json", "databaseId")
    return json.loads(runs)[0]["databaseId"]


def job_logs(run_id):
    jobs = json.loads(gh("run", "view", str(run_id), "--json", "jobs"))["jobs"]
    for job in jobs:
        if job["name"].startswith("Integration Group"):
            yield gh("api", "--allow-escape-sequences", f"repos/comet-ml/opik/actions/jobs/{job['databaseId']}/logs")


def top_level_classes():
    """Maps each name Surefire can print for a top-level test class (its FQCN or its @DisplayName) to the FQCN."""
    names = {}
    for path in TEST_DIR.rglob("*.java"):
        if not path.name.endswith(("Test.java", "Tests.java")):
            continue
        fqcn = ".".join(path.relative_to(TEST_DIR).with_suffix("").parts)
        names[fqcn] = fqcn
        source = path.read_text()
        declaration = re.search(rf"\bclass {re.escape(path.stem)}\b", source)
        if declaration:
            display_names = re.findall(r'@DisplayName\("((?:[^"\\]|\\.)*)"\)', source[:declaration.start()])
            if display_names:
                names.setdefault(display_names[-1], fqcn)
    return names


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--run", type=int, help="Backend Tests run id (default: the last green run on main)")
    parser.add_argument("--log", type=pathlib.Path, help="read job logs from this file instead of GitHub")
    args = parser.parse_args()

    logs = [args.log.read_text()] if args.log else list(job_logs(args.run or last_green_run()))
    classes = top_level_classes()
    durations = {}
    for log in logs:
        for line in ANSI.sub("", log).splitlines():
            match = ROW.search(line)
            if match and match.group(2) in classes:
                fqcn = classes[match.group(2)]
                seconds = float(match.group(1).replace(",", ""))
                # A class and one of its @Nested classes can share a display name; the class row is the larger one.
                durations[fqcn] = max(durations.get(fqcn, 0.0), seconds)

    OUTPUT.write_text("".join(f"{fqcn}\t{seconds:.0f}\n" for fqcn, seconds in sorted(durations.items())))
    print(f"Wrote {len(durations)} class durations to {OUTPUT.relative_to(REPO_ROOT)}")


if __name__ == "__main__":
    main()
