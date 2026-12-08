# GitHub Workflows and Actions

## Scope & Inheritance

- This file contains guidance for `.github/workflows` and `.github/actions` only.
- Follow `../AGENTS.md` for shared monorepo workflow, PR, and security policy.

## Artifacts in GitHub workflows

GitHub masks secrets in job logs, not in uploaded artifacts. A job that references `secrets.*` and uploads artifacts must check the files first:

- Add a step with `id: secret-scan` before the first `actions/upload-artifact` step, running `python3 .github/scripts/check_reports_for_secrets.py` with every upload path (files, directories or globs, as written in `path:`).
- Give that step `SCAN_SECRET_<NAME>: ${{ secrets.<NAME> }}` for every secret the job uses, including secrets from the workflow-level `env`.
- Give the scan step an `if:` (`failure()` or `always()`), and make every upload's `if:` that condition `&& steps.secret-scan.outcome == 'success'`, e.g. `failure() && steps.secret-scan.outcome == 'success'`. More conditions can follow with `&&`, never `||`.
- Don't cache paths that can hold a secret: pull requests can restore caches saved on `main`, and the scan can't gate a cache save. A cached path in a job with secrets needs a reason under `caches` in `.github/artifact-secret-scan.yml`.
- In E2E tests, never type a real key into the UI: create provider keys through the API (`tests_end_to_end/e2e/core/provider-keys.ts`).

The `🔒 artifact secret scan` pre-commit hook (`scripts/check_workflow_artifact_secrets.py`) enforces the first four rules. A job that should skip the scan needs an entry with a reason in `.github/artifact-secret-scan.yml`.
