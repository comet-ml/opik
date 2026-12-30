# Contributing to Opik

Thanks for your interest in contributing to Opik.

If you are looking for setup instructions and contribution workflows, start with our docs:

- Contribution overview: <https://www.comet.com/docs/opik/contributing/overview>
- Local development setup: <https://www.comet.com/docs/opik/contributing/guides/local-development>

You can also read and edit those docs directly in this repository:

- `apps/opik-documentation/documentation/fern/docs-v2/contributing/overview.mdx`
- `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/local-development.mdx`

Please review the CLA before contributing:

- <https://github.com/comet-ml/opik/blob/main/CLA.md>

## Repository layout at a glance

- `apps/`: deployable services and product surfaces (backend, frontend, docs, and supporting backends)
- `sdks/`: SDKs (`python`, `typescript`, `opik_optimizer`) and code generation
- `tests_end_to_end/installer_utils/`: stack health checks used by CI
- `deployment/`: Docker and Helm deployment assets

## Component-specific guides

- Backend:
  - Docs: <https://www.comet.com/docs/opik/contributing/guides/backend>
  - Source: `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/backend.mdx`
- Frontend:
  - Docs: <https://www.comet.com/docs/opik/contributing/guides/frontend>
  - Source: `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/frontend.mdx`
  - Design system: UI changes follow Oort, `.agents/skills/oort/SKILL.md`. It says which component to use for which job, which tokens and words to use, and which checks a UI change must pass.
- Python SDK:
  - Docs: <https://www.comet.com/docs/opik/contributing/guides/python-sdk>
  - Source: `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/python-sdk.mdx`
- TypeScript SDK:
  - Docs: <https://www.comet.com/docs/opik/contributing/guides/typescript-sdk>
  - Source: `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/typescript-sdk.mdx`
- Documentation:
  - Docs: <https://www.comet.com/docs/opik/contributing/guides/documentation>
  - Source: `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/documentation.mdx`
- Agent Optimizer SDK:
  - Docs: <https://www.comet.com/docs/opik/contributing/guides/agent-optimizer-sdk>
  - Source: `apps/opik-documentation/documentation/fern/docs-v2/contributing/guides/agent-optimizer-sdk.mdx`

## Fast path

1. Open or confirm a tracked issue first (`Fixes #...` or `Resolves #...`).
2. Create a branch: `{username}/{ticket}-{summary}` where ticket is `OPIK-####`, `issue-####`, or `NA`.
3. Keep changes scoped to the requested area.
4. Run relevant formatters, linters, and tests before opening a PR.
5. Open a draft PR with GitHub CLI: `gh pr create --draft`.
6. Fill `.github/pull_request_template.md` completely.

## Pull request policy for external contributors

These rules apply to contributors without write access to this repository. They help us review every pull request with care.

- **Up to 3 open pull requests at a time.** If you open more, we reserve the right to close them. A pull request that you open (or reopen) while you already have 3 open is closed automatically.
- **Respond within 2 weeks of a review.** If a pull request has no update (new commits or replies) for 2 weeks after our latest review, it is closed automatically. Reviews from maintainers and from the Baz review bot both count. We post a reminder comment a few days before we close it. An approved pull request is not affected.

When you are ready to continue, open a new pull request or ask a maintainer to reopen the closed one.

Both rules are enforced by [`.github/workflows/external_pr_policy.yml`](.github/workflows/external_pr_policy.yml). Maintainers can add the `keep-open` label to a pull request to exclude it from the 2-week rule.

## GitHub Actions workflows

Workflow files in `.github/workflows/` are validated with [actionlint](https://github.com/rhysd/actionlint), which runs as a hook in the unified `🐙 Code Quality` workflow (and locally via pre-commit) on changed workflow files. The pre-commit framework builds the pinned actionlint from source automatically — no manual install needed. Run `make hooks` once per clone to enable it locally.

Workflows are also scanned for **security** issues with [zizmor](https://github.com/zizmorcore/zizmor) (Trail of Bits), which runs as a hook in the same `🐙 Code Quality` workflow (and locally via pre-commit) on changed workflow and composite-action files. actionlint and zizmor solve different problems: actionlint asks *"will this YAML run?"* (syntax, expressions, shellcheck on `run:` blocks); zizmor asks *"if it runs, can it be exploited?"* (template injection, dangerous triggers, excessive `GITHUB_TOKEN` permissions, cache poisoning). The pre-commit framework installs the pinned zizmor automatically — no manual install needed.

- **Severity floor.** The hook runs at `--min-severity high --persona regular --offline`, so it blocks only high-confidence, high-severity findings and never makes network calls (no GitHub API rate limits). Lower-severity findings are surfaced by running zizmor directly (below) but are not PR-blocking.
- **Rule tuning** lives in [`.github/zizmor.yml`](.github/zizmor.yml) (auto-discovered). The `unpinned-uses` rule (pin every `uses:` to a commit SHA) is currently disabled there pending a separate SHA-pinning migration; re-enabling it is the final step of that follow-up.
- **Run it locally** against the whole repo: `brew install zizmor` (or `cargo install zizmor`), then `zizmor --offline .github/workflows/`. To reproduce exactly what CI blocks on, add `--min-severity high --persona regular`.
- **Suppressing a finding** must be explicit and justified — never silent. Use an inline `# zizmor: ignore[<audit-id>]` comment with a short rationale (see the `pull_request_target` exemption in [`.github/workflows/labeler.yml`](.github/workflows/labeler.yml) for the pattern), or a scoped entry in `.github/zizmor.yml`.
- **Fixing `template-injection`.** Don't interpolate `${{ … }}` directly into a `run:` shell body; hoist the expression into the step's `env:` block and reference it as a shell variable (`"${MY_VAR}"`, quoted). This keeps attacker-influenceable values (branch names, PR titles, usernames) out of the shell's parse phase.

Every workflow job that has `runs-on:` must set `timeout-minutes`, at most 60. Without it a job gets GitHub's 360-minute default, so one hung step can hold a runner for 6 hours. The `⏱️ arbitre` hook checks this with two rules of [arbitre](https://github.com/jdx/arbitre), `missing-timeout` and `timeout-too-long`, in the same `🐙 Code Quality` workflow and locally via pre-commit. The pre-commit framework installs the pinned arbitre itself, and it runs offline.

- **Sizing a timeout.** Use about twice the job's P95 run time from recent runs, and at least 5 minutes.
- **The cap** is `max` in [`.github/arbitre.yaml`](.github/arbitre.yaml). Jobs that call a reusable workflow (`uses:` at job level) can't set a timeout and aren't checked. Timeouts set by an expression aren't checked either: keep their values at most 60 where they're defined.
- **A job that really needs more than 60 minutes** gets a comment line with the reason, then `# arbitre ignore=timeout-too-long` on the line right above its `timeout-minutes`. That directive must be the whole comment: any text after it, such as the reason, makes arbitre ignore it.
- **To run it yourself**, use `pre-commit run arbitre-timeouts --files <workflow>`, or `--all-files` for every workflow.

### E2E tests on pull requests from forks

E2E workflows are skipped on pull requests opened from a fork, and their checks will show as **skipped** rather than passed or failed. This is expected and is not something your PR can fix.

GitHub gives fork-originated `pull_request` events a read-only `GITHUB_TOKEN` and no repository secrets, regardless of a workflow's `permissions:` block, and regardless of whether a maintainer approved the run. The end-to-end suite is maintained outside this repository and needs credentials to fetch, and the shared E2E build pushes images to GHCR, so neither works from a fork. Skipping keeps those structural failures from showing up as red checks you cannot act on.

A maintainer can run the E2E suite against your branch before merging.

## Dockerfiles

Dockerfiles are linted with [hadolint](https://github.com/hadolint/hadolint), which runs as a hook in the unified `🐙 Code Quality` workflow (and locally via pre-commit) on changed Dockerfiles. It uses hadolint's default rule set; the handful of intentionally-suppressed rules are annotated inline in each Dockerfile with a `# hadolint ignore=` comment and a reason. The hook runs hadolint via its Docker image, so it needs only Docker — no manual install. To run it directly on a single file: `docker run --rm -i ghcr.io/hadolint/hadolint < path/to/Dockerfile`.

## Shell scripts

Standalone shell scripts (`*.sh`) are linted with [ShellCheck](https://github.com/koalaman/shellcheck), which runs as a hook in the unified `🐙 Code Quality` workflow (and locally via pre-commit) on changed scripts; inline `run:` shell in workflows is covered separately by actionlint. It runs at ShellCheck's default severity (every finding, down to style). No rules are disabled repo-wide; a deliberate exception is a `# shellcheck disable=SCxxxx` directive next to the code, with a reason. The hook runs ShellCheck via its Docker image, so it needs only Docker — no manual install. To run it on a single file: `pre-commit run shellcheck --files path/to/script.sh` (or `shellcheck -x -P SCRIPTDIR path/to/script.sh` with a local install).

## Secret scanning

Every commit is scanned for hardcoded secrets (API keys, tokens, credentials, private keys) with [betterleaks](https://github.com/betterleaks/betterleaks), the successor to gitleaks from the same maintainers. It runs as a hook locally via pre-commit and in the unified `🐙 Code Quality` workflow on every changed file. The pre-commit framework builds the pinned version from source, so no manual install is needed. The scan is offline and prints findings redacted.

E2E report folders are also checked for the job's secrets before they are uploaded as artifacts (`.github/scripts/check_reports_for_secrets.py`, which reads every `SCAN_SECRET_*` variable of the step). Its unit tests run as a pre-commit hook whenever the script changes.

A job that uses secrets and uploads artifacts must run that check first. The `🔒 artifact secret scan` hook (`scripts/check_workflow_artifact_secrets.py`) enforces it on every workflow change: a step with `id: secret-scan` before the first upload, a `SCAN_SECRET_<NAME>` env entry for every secret the job references, every upload path passed to the check, an `if:` on the scan step such as `failure()`, and each upload's `if:` set to that condition `&& steps.secret-scan.outcome == 'success'` (more conditions can follow with `&&`). Such a job can't cache a path unless it is listed with a reason under `caches`, because the check can't gate a cache save and pull requests can restore caches saved on `main`. A job that should skip the check needs an entry with a reason in [`.github/artifact-secret-scan.yml`](.github/artifact-secret-scan.yml). The hook runs in the unified `🐙 Code Quality` workflow and locally via pre-commit (`make hooks` once per clone); pre-commit installs its `pyyaml` dependency itself.

- **If it flags a real secret**, remove it, and rotate it if it was ever pushed anywhere. Don't allowlist it.
- **To run it yourself**, use `pre-commit run betterleaks --files <paths>`, or `pre-commit run betterleaks --all-files` for the whole tree.
- **Suppressing a false positive** must be explicit and justified, and must not copy the value anywhere new:
  - Add an inline `betterleaks:allow` comment with a short reason on the flagged line.
  - If the line can't hold a comment (inside a shell string, or a rendered docs code block), add its fingerprint (`path:rule:line`, using the rule, path and line printed with the finding) to [`.betterleaksignore`](.betterleaksignore).
  - Only obvious placeholder words (such as `password` or `changeit`) go in [`.betterleaks.toml`](.betterleaks.toml), as exact, anchored entries scoped to the rule that flags them. Never list a value there that looks like a real secret, even a harmless one.
  - Never exclude whole paths or directories: that would let real secrets in those paths through.

## SQL query construction (Java backend)

Production Java under `apps/opik-backend/src/main/java/` is scanned with [semgrep](https://semgrep.dev/) for SQL assembled by string formatting, as a hook in the unified `🐙 Code Quality` workflow (and locally via pre-commit). The rules live in [`.semgrep/`](.semgrep/), with the conventions they enforce documented in the root [`AGENTS.md`](AGENTS.md) (Security & Configuration) and the backend skill.

## OpenAPI spec resolution (Java backend)

Changes to the backend's main sources, resources or `pom.xml` run `swagger:resolve` (via `mvn compile`) as a hook in the unified `🐙 Code Quality` workflow, so a change that breaks OpenAPI spec generation fails the PR. It needs a full backend compile, so it is a CI-only hook (`stages: [manual]`) and does not run on `git commit`. To run it locally (needs the backend toolchain: JDK 25 and Maven, as for building the backend): `pre-commit run swagger-resolve --hook-stage manual --all-files`.

## Static analysis (Java backend)

Changes to the backend's sources or `pom.xml` are analyzed with [Error Prone](https://errorprone.info/), which runs as a hook in the unified `🐙 Code Quality` workflow on main and test sources, so a known bug pattern (an ignored return value, a broken `equals`, a format-string mismatch) fails the PR. Only Error Prone's ERROR-level checks fail it. The hook hides warnings; to see them, run `mvn test-compile -Perrorprone` in `apps/opik-backend` (javac prints at most 100 each for main and test sources). The analysis is in the backend `pom.xml`'s opt-in `errorprone` profile, so other builds don't run it. It needs a full backend compile, so it is a CI-only hook (`stages: [manual]`) and does not run on `git commit`. To run it locally (JDK 25 and Maven): `pre-commit run errorprone --hook-stage manual --all-files`, or `mvn test-compile -Perrorprone` in `apps/opik-backend`. A deliberate exception is a `@SuppressWarnings("<CheckName>")` on the narrowest element, with a comment giving the reason.

## Generated files (do not edit manually)

- `apps/opik-backend/src/main/resources/model_prices_and_context_window.json`
- `apps/opik-frontend/src/data/model_prices_and_context_window.json`
- `apps/opik-backend/src/main/resources/model_prices_openrouter.json`
- `apps/opik-frontend/src/data/model_prices_openrouter.json`

These files are regenerated by automation from upstream `BerriAI/litellm` and, for OpenRouter models, from OpenRouter's model list (`scripts/update_openrouter_model_prices.py`). Use the updater workflow or approved automation, not direct edits.

## Commit and PR conventions

- First commit (used as PR title source):
  - `[<TICKET-KEY>] [BE|FE|SDK|DOCS|INFRA|NA] <type>: <summary>`
- Follow-up commits:
  - `<type>(<scope>): <summary>` where type is one of `feat`, `fix`, `refactor`, `test`, `docs`, `chore`.
- Include screenshots/videos for user-facing UI changes.
- Keep customer names, non-public internal references, and sensitive operational context out of public PR text.

### Referencing Jira tickets in commit messages and the PR body

The GitHub for Jira app links a PR to a Jira ticket's Development panel whenever it finds an issue key (`OPIK-1234`, project key + hyphen + digits) in the branch name, PR title, PR body, or any commit message. It matches on the pattern alone — it can't tell "this PR resolves the ticket" from "this just mentions it" — and the link can't be removed afterward. To keep a ticket's Development panel reflecting only the work that actually touched it:

- Tickets this PR **resolves** → keep the hyphen: `OPIK-1234`. Jira links/URLs are fine and wanted. A PR may resolve more than one ticket — list all of them this way.
- Tickets **related but not resolved** in this PR (an escalation, a fix that references an older ticket — anything not in the PR title or branch) → replace the hyphen with an underscore (`OPIK_7000`) so the scanner can't match it, and do **not** paste a Jira URL for them (the URL contains the hyphenated key and links anyway).
- Branch name, PR title, and the `## Issues` section are unaffected — resolved tickets use normal `OPIK-1234` keys there.

This applies to new PRs only; once a stray key has linked a ticket it generally can't be un-linked.

## AI-assisted contributions

AI assistance is allowed, but human authors remain accountable for correctness, licensing, and security.

Rules:

- Always run relevant tests/linters for touched code.
- Always be explicit about human/users interaction with produced output.
- Always review prior issues, pull requests, and existing code for related solutions.
- Always address system-generated reviews (Baz, Greptile).
- Never submit unreviewed AI output.
- Never include secrets, tokens, private prompts, internal system instructions, or customer-sensitive data in generated/public content.
- Never disclose vulnerabilities, exploit steps, or incident details in public issues/PRs (use private maintainer/security channels).
- Include the PR template AI watermark/disclosure block when AI is used.

## Code quality (pre-commit)

Linters and formatters are orchestrated by the [pre-commit](https://pre-commit.com/) framework
from the single root `.pre-commit-config.yaml` (the source of truth for which checks run on which paths).

- Install once per clone: `pip install pre-commit` (or `brew install pre-commit`), then `make hooks`.
  Use pre-commit 3.0+ (developed on 4.x); the hook is shared across all worktrees, so install it once.
- On commit, only the hooks matching your changed files run. If a formatter fixes a file, the commit
  is aborted and the fixes are left **unstaged** — review them, `git add`, and commit again.
- Run the same checks over your whole branch diff: `make precommit`. Full-repo audit: `make precommit-all`.
- Java (Spotless), frontend and generative UI engine (oxlint + oxfmt + typecheck), TypeScript SDK (ESLint + typecheck) hooks use the repo's own Maven/Node toolchains,
  so they only run for contributors already set up for those areas.

## Agent/editor setup

Claude Code, Cursor, Codex and other coding agents read the committed files below directly. There is nothing to
install, generate or sync, and it works the same in every clone and git worktree.

| What | Where | Read by |
|---|---|---|
| Guidance | `AGENTS.md` at the root and in each module; `CLAUDE.md` beside each is a symlink to it | every agent (Claude Code through `CLAUDE.md`) |
| Skills, including workflows run by name (`/create-pr`) | `.agents/skills/<name>/SKILL.md`; `.claude/skills` is a symlink to it | Codex, Cursor, Copilot and others natively, Claude Code through the link |
| Subagents | `.claude/agents/` | Claude Code and Cursor |
| MCP servers | `.mcp.json`; `.cursor/mcp.json` is a symlink to it | Claude Code and Cursor |

- Adding a module guide: create `AGENTS.md`, then `ln -s AGENTS.md CLAUDE.md` beside it. The `claude-md-links`
  pre-commit hook checks the pair. Symlinks need `git config core.symlinks true` (on Windows, Developer Mode too).
- MCP servers (named `opik-*`, package versions pinned): Atlassian (Jira), Sentry and Notion are the vendors' remote servers with OAuth: sign in once with
  `/mcp` in Claude Code (Cursor asks on first use). Slack's official server needs a registered Slack app, so it is
  not in `.mcp.json`: connect it in your agent (Claude Code: the Slack plugin), see `.agents/docs/SLACK_MCP_SETUP.md`.
  GitHub goes through the `gh` CLI. No MCP server needs a token; never write one into `.mcp.json`: it is committed.
- Claude Code asks once per checkout before it starts the servers in `.mcp.json`, and a repo cannot approve its own
  servers. To approve them once for every clone and worktree, add this to your own `~/.claude/settings.json`:
  `"enabledMcpjsonServers": ["opik-atlassian", "opik-chrome-devtools", "opik-context7", "opik-notion", "opik-playwright", "opik-sentry"]`. The `opik-` prefix keeps this from approving another repo's servers. For a personal server or override, use
  `claude mcp add --scope local` or your own `~/.cursor/mcp.json`.
- Personal skills, agents and instructions do not go in the repo: use `~/.claude/` (or your tool's user folder)
  and `CLAUDE.local.md`, which is git-ignored.
- **Before you pull this change** (git treats these files as ignored, so it replaces them without a warning):
  - a `CLAUDE.md` you wrote yourself: move it to `CLAUDE.local.md`; the pull replaces it with a symlink;
  - personal MCP servers in `.mcp.json`: re-add them with `claude mcp add --scope local …`; the committed file replaces it;
  - personal skills in `.claude/skills/`: move them to `~/.claude/skills/`; the folder becomes a symlink;
  - personal agents in `.claude/agents/`: move them to `~/.claude/agents/`; they would show as untracked, and
    `git add -A` would commit them.

  After the pull, delete the leftovers that agents would still load:
  `rm -rf .claude/rules .claude/commands .agents/generated AGENTS.override.md`.
- Claude Code worktrees under `.claude/worktrees/` also load the main checkout's root guide, because Claude Code reads
  `CLAUDE.md` from every parent folder. It is the same guide unless your branch changes it.
- Git hooks: `make hooks` (installs the pre-commit framework hook; see Code quality above)
