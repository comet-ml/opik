#!/usr/bin/env python3
"""Require a secret scan before every artifact upload in a job that holds secrets.

GitHub masks secrets in job logs only, not inside uploaded artifacts. A job that
references `secrets.*` and uploads artifacts must run
.github/scripts/check_reports_for_secrets.py in a step with id `secret-scan`
first, pass it every secret as SCAN_SECRET_<NAME>, pass it every upload path, and
gate each upload on that step. Such a job may only cache paths listed with a reason,
because the scan can't gate a cache save and pull requests can restore caches saved
on main. Opt-outs live in .github/artifact-secret-scan.yml.

Usage: check_workflow_artifact_secrets.py [REPO_ROOT]
"""

import re
import sys
from pathlib import Path

import yaml

SCAN_SCRIPT = ".github/scripts/check_reports_for_secrets.py"
SCAN_STEP_ID = "secret-scan"
SCAN_PREFIX = "SCAN_SECRET_"
CACHE_ACTIONS = ("actions/cache@", "actions/cache/save@")
SCAN_PASSED = f"steps.{SCAN_STEP_ID}.outcome == 'success'"
EXPRESSION = re.compile(r"\$\{\{(.*?)\}\}", re.DOTALL)
SECRET_REFERENCE = re.compile(r"(?<![\w.])secrets\.([A-Za-z_][A-Za-z0-9_]*)")
# The automatic token expires with the job, and nearly every job uses it.
IGNORED_SECRETS = {"GITHUB_TOKEN"}


def referenced_secrets(node) -> set[str]:
    if isinstance(node, dict):
        return set().union(*(referenced_secrets(v) for v in node.values()), set())
    if isinstance(node, list):
        return set().union(*(referenced_secrets(v) for v in node), set())
    if isinstance(node, str):
        return {
            name
            for expression in EXPRESSION.findall(node)
            for name in SECRET_REFERENCE.findall(expression)
        }
    return set()


def job_secrets(job: dict, workflow_env: dict) -> set[str]:
    return (
        referenced_secrets(job) | referenced_secrets(workflow_env)
    ) - IGNORED_SECRETS


def is_upload(step: dict) -> bool:
    return str(step.get("uses", "")).startswith("actions/upload-artifact@")


def is_cache(step: dict) -> bool:
    return str(step.get("uses", "")).startswith(CACHE_ACTIONS)


def upload_paths(step: dict) -> list[str]:
    path = (step.get("with") or {}).get("path", "")
    return [
        line.strip()
        for line in str(path).splitlines()
        if line.strip() and not line.strip().startswith("!")
    ]


def normalized(condition) -> str:
    return " ".join(str(condition or "").split())


def has_top_level_or(condition: str) -> bool:
    depth, quoted = 0, False
    for index, char in enumerate(condition):
        if char == "'":
            quoted = not quoted
        elif not quoted and char in "()":
            depth += 1 if char == "(" else -1
        elif not quoted and depth == 0 and condition.startswith("||", index):
            return True
    return False


def without_expression_spaces(text: str) -> str:
    return EXPRESSION.sub(lambda m: "${{" + "".join(m.group(1).split()) + "}}", text)


def scanned_paths(scan: dict) -> list[str]:
    text = "\n".join(
        [str(scan.get("run", "")), *map(str, (scan.get("env") or {}).values())]
    )
    return [
        token.rstrip("/")
        for token in re.findall(r"[^\s'\"\\]+", without_expression_spaces(text))
    ]


def is_scanned(path: str, scanned: list[str]) -> bool:
    path = without_expression_spaces(path).rstrip("/")
    return any(path == token or path.startswith(token + "/") for token in scanned)


def composite_steps(root: Path, step: dict) -> list[dict]:
    uses = str(step.get("uses", ""))
    if not uses.startswith("./"):
        return []
    for name in ("action.yml", "action.yaml"):
        action = root / uses / name
        if action.is_file():
            return ((yaml.safe_load(action.read_text()) or {}).get("runs") or {}).get(
                "steps"
            ) or []
    return []


def cached_paths(root: Path, job: dict) -> list[str]:
    return [
        path
        for step in job.get("steps") or []
        for inner in [step, *composite_steps(root, step)]
        if is_cache(inner)
        for path in upload_paths(inner)
    ]


def check_job(
    root: Path, key: str, job: dict, secrets: set[str], not_credentials: set[str]
) -> list[str]:
    steps = job.get("steps") or []
    uploads = []
    for index, step in enumerate(steps):
        inner = [s for s in [step, *composite_steps(root, step)] if is_upload(s)]
        if inner:
            paths = [p for upload in inner for p in upload_paths(upload)]
            uploads.append((index, step, paths))
    if not uploads or not secrets:
        return []

    scan_index, scan = next(
        (
            (i, s)
            for i, s in enumerate(steps)
            if s.get("id") == SCAN_STEP_ID and SCAN_SCRIPT in str(s.get("run", ""))
        ),
        (None, None),
    )
    if scan is None:
        return [
            (
                f"{key}: uploads artifacts while it uses secrets ({', '.join(sorted(secrets))}), "
                f"but has no `{SCAN_STEP_ID}` step running {SCAN_SCRIPT}. "
                "Add one, or exempt the job in .github/artifact-secret-scan.yml with a reason."
            )
        ]

    errors = []
    first_upload = uploads[0][0]
    if scan_index > first_upload:
        errors.append(
            f"{key}: the `{SCAN_STEP_ID}` step must run before the first upload"
        )
    scan_env = scan.get("env") or {}
    for name in sorted(secrets - not_credentials):
        value = str(scan_env.get(f"{SCAN_PREFIX}{name}", ""))
        if name not in referenced_secrets(value):
            errors.append(
                f"{key}: the `{SCAN_STEP_ID}` step needs "
                f"`{SCAN_PREFIX}{name}: ${{{{ secrets.{name} }}}}` in its env"
            )
    scanned = scanned_paths(scan)
    scan_condition = normalized(scan.get("if"))
    if not scan_condition:
        errors.append(
            f"{key}: give the `{SCAN_STEP_ID}` step an `if:` such as `failure()` or "
            "`always()`, or it is skipped when the job fails and so are the uploads"
        )
    gate = f"{scan_condition} && {SCAN_PASSED}"
    for _, step, paths in uploads:
        label = step.get("name") or step.get("uses")
        condition = normalized(step.get("if"))
        gated = condition == gate or condition.startswith(f"{gate} && ")
        if scan_condition and (not gated or has_top_level_or(condition)):
            errors.append(
                f"{key}: upload '{label}' needs `if: {gate}`, with any other "
                "conditions after it joined by `&&`, so it runs only when the scan ran and passed"
            )
        for path in paths:
            if not is_scanned(path, scanned):
                errors.append(
                    f"{key}: upload '{label}' path `{path}` is not passed to the `{SCAN_STEP_ID}` step"
                )
    return errors


def check_repo(root: Path) -> list[str]:
    config = (
        yaml.safe_load((root / ".github" / "artifact-secret-scan.yml").read_text())
        or {}
    )
    exempt = config.get("exempt_jobs") or {}
    caches = config.get("caches") or {}
    not_credentials = set(config.get("not_credentials") or {})
    errors = [
        f".github/artifact-secret-scan.yml: `{name}` needs a reason"
        for section in (exempt, caches, config.get("not_credentials") or {})
        for name, reason in section.items()
        if not str(reason or "").strip()
    ]
    seen_jobs, seen_caches = set(), set()
    for path in sorted((root / ".github" / "workflows").glob("*.y*ml")):
        workflow = yaml.safe_load(path.read_text()) or {}
        for job_id, job in (workflow.get("jobs") or {}).items():
            key = f"{path.name}:{job_id}"
            seen_jobs.add(key)
            if key in exempt:
                continue
            job = job or {}
            secrets = job_secrets(job, workflow.get("env") or {})
            errors += check_job(root, key, job, secrets, not_credentials)
            if not secrets:
                continue
            for cached in cached_paths(root, job):
                cache_key = f"{key}:{cached}"
                seen_caches.add(cache_key)
                if cache_key not in caches:
                    errors.append(
                        f"{key}: caches `{cached}` while it uses secrets. The scan can't "
                        "gate a cache save, and pull requests can restore caches saved on "
                        f"main. Keep secrets out of that path and list `{cache_key}` "
                        "under `caches` in .github/artifact-secret-scan.yml with a reason."
                    )
    errors += [
        f".github/artifact-secret-scan.yml: exempt job `{key}` does not exist"
        for key in sorted(set(exempt) - seen_jobs)
    ]
    errors += [
        f".github/artifact-secret-scan.yml: cache `{key}` is not cached by a job that uses secrets"
        for key in sorted(set(caches) - seen_caches)
    ]
    return errors


def main(argv: list[str]) -> int:
    root = Path(argv[0]) if argv else Path(__file__).resolve().parent.parent
    errors = check_repo(root)
    for error in errors:
        print(error)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
