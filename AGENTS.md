# Repository Guidelines

## Scope & Inheritance

- This is the canonical monorepo guide for shared contribution policy.
- Module-level `AGENTS.md` files should keep only module-specific guidance and reference this file for shared rules.
- Before changing files in one of these areas, read its guide too: `apps/opik-backend/AGENTS.md` (Java backend;
  reactive threading: blocking or I/O calls in a `Mono`/`Flux` go through `Offload`), `apps/opik-frontend/AGENTS.md`, `apps/opik-documentation/AGENTS.md`, `sdks/python/AGENTS.md`,
  `sdks/typescript/AGENTS.md`, `sdks/opik_optimizer/AGENTS.md`, `sdks/genui/AGENTS.md`, `.github/AGENTS.md`
  (workflows and actions; a job that uses secrets runs the secret scan before uploading artifacts).

## Project Structure & Module Organization

This repository is a multi-module Opik codebase. Main areas:

- `apps/opik-backend`: Java backend (source in `src/main/java`, tests in `src/test/java`).
- `apps/opik-frontend`: React/TypeScript frontend (`src` and related assets/config).
- `apps/opik-documentation`: documentation website and generated API docs.
- `sdks/python`, `sdks/typescript`, `sdks/opik_optimizer`: SDK packages and examples.
- `sdks/genui`: the generative UI engine: the iframe host and HTML contract for generated views, the tokens and the authoring guidance.
- `deployment`, `scripts`, `extensions`: infra, tooling, and integration extension points.
- `tests_end_to_end/installer_utils`: stack health checks used by CI. The Playwright end-to-end suite is maintained outside this repository.
- `tests_load`: performance test suite.

## Build, Test, and Development Commands

- `./opik.sh` — run default local stack via Docker.
- `./opik.sh --build` — rebuild images and run the full stack.
- `./opik.sh --verify` — run stack health checks.
- `./opik.sh --stop` — stop local services.
- `scripts/dev-runner.sh` — fast local process mode (BE + FE).
- `scripts/dev-runner.sh --be-only-restart` — backend-focused local development.
- `scripts/dev-runner.sh --build-be` / `--build-fe` — build one side only.
- `scripts/dev-runner.sh --lint-be` — Java lint/format checks.
- `scripts/dev-runner.sh --lint-fe` — frontend lint/type checks via `npm`.
- `cd apps/opik-frontend && npm run lint && npm run test` — run oxlint, oxfmt check, stylelint + Vitest.
- `cd apps/opik-frontend && npm run build` — production frontend build.
- `cd apps/opik-backend && mvn test` — backend unit/integration tests.
- `cd apps/opik-backend && mvn spotless:apply` — apply Java formatting.
- `cd sdks/python && pip install -e ".[evaluation]" && pip install -r tests/test_requirements.txt && pip install -r tests/unit/test_requirements.txt && pytest tests/unit tests/e2e` — Python SDK test suites. The `evaluation` extra is what brings LiteLLM: without it the LLM-judge, simulated-user and `opik.integrations.litellm` tests fail to import.
- `make precommit` — run pre-commit hooks on changed files (vs origin/main) from the root `.pre-commit-config.yaml` across all modules (do not duplicate per-module command lines in multiple places).
- `cd sdks/typescript && npm run lint && npm run test && npm run build` — TS SDK checks.
- `cd sdks/genui && npm ci && npm run ci` — engine checks, as CI runs them: lint, typecheck, build, smoke, Python tests (`npm run lint:fix` applies oxlint fixes and oxfmt); `npm run build && npm run check` for the browser checks.

## Coding Style & Naming Conventions

Module-specific coding rules live in the module `AGENTS.md` files and skill docs (for example
`.agents/skills/python-sdk/good-code.md`). Everywhere:

- No docstrings or JSDoc beyond what the module's conventions require.
- A generic loader, registry or framework needs a design doc or ADR before it lands.
- UI in `apps/opik-frontend` follows Oort, Opik's design system: `.agents/skills/oort/SKILL.md`.

## Testing Guidelines

- Frameworks: Vitest (frontend + TS SDK), Maven/JUnit (backend), pytest (Python SDK).
- Naming conventions:
  - Java: `*Test.java` in `apps/opik-backend/src/test/java`.
  - Python: `test_*.py` grouped under `tests/unit`, `tests/integration`, `tests/e2e`.
  - TypeScript/JS: `*.test.ts` under `tests`.
- Cover changed behavior with unit tests first; add integration/E2E when cross-layer behavior changes.
  - Backend exception: test black box first, at the entry points (see `.agents/skills/opik-backend/testing.md`).
- For SDK integration tests requiring external services, document any required keys in the PR.
- For end-to-end execution across backend/frontend, use `./opik.sh` or `scripts/dev-runner.sh` to start local services.

## Agent Contribution Workflow

- Skills live in `.agents/skills/<name>/SKILL.md` (`.agents/skills/README.md` is the index). Workflow skills such
  as `create-pr` or `review-github-pr` run only when asked by name. Subagents live in `.claude/agents/`.
- Bug fixes: reproduce with a failing test first.
- Run `pre-commit` on the files you changed (`make precommit`), not with `--all-files`, unless a cleanup migration
  needs repository-wide normalization.
- Run the relevant unit tests before requesting review.
- Use the GitHub CLI for the PR flow, and open draft PRs first (`gh pr create --draft`). Link tracked work with
  `Fixes #<id>` or `Resolves #<id>`.

## Commit & Pull Request Guidelines

- Follow existing component prefixes (`[FE]`, `[SDK]`, `[DOCS]`, `[NA]`, `[INFRA]`, etc.).
- Include screenshots or short recordings for user-visible UI changes when possible.

### Branch Naming

`{username}/{ticket}-{summary}`

- `andrescrz/OPIK-2180-add-feature`
- `user/issue-123-fix-bug`
- `user/NA-hotfix-description`

### Commit Format

First commit in branch (used as PR title source):
`[<TICKET-KEY>] [COMPONENT] <type>: description`

- `[OPIK-1234] [BE] feat: add create trace endpoint`
- `[issue-123] [FE] fix: guard empty state`
- `[NA] [DOCS] docs: update API documentation`

Follow-up commits (preferred):
`<type>(<scope>): description`

- `feat(metrics): add project chart filters`
- `fix(api): handle null feedback score`
- `test(backend): cover trace creation`

`Revision N: ...` is a last-resort fallback only.

### PR Title

`[<TICKET-KEY>] [COMPONENT] <type>: description`

### PR Body

Follow `.github/pull_request_template.md`. CI (`pr-lint`) fails the PR if any of these exact headings is missing:
`## Details`, `## Change checklist`, `## Issues`, `## Testing`, `## Documentation`. Never substitute your own
structure (e.g. `## Summary` / `## Test Plan`); a section that does not apply gets `N/A`. Fill in `## AI-WATERMARK`
too (Tools, Model(s), Scope, Human verification). The `create-pr` skill has the rest, including how to write
`## Details` (short, user-visible behavior, Before / After when it helps).

### Jira Key References (commit messages & PR body)

The GitHub for Jira app links a PR to a ticket's Development panel whenever it finds an issue key matching `[A-Z][A-Z0-9]+-\d+` (project key, literal hyphen, digits) in the branch name, PR title, PR body, or any commit message. It matches on the regex alone — it cannot tell "this PR resolves the ticket" from "this just mentions it" — and the resulting link cannot be removed afterward. So free text must only contain hyphenated keys for tickets the PR actually resolves.

- Tickets this PR **resolves** → keep the hyphen: `OPIK-1234`. Jira links/URLs are fine and wanted (you want these to link). A PR may resolve more than one ticket — list every resolved key this way.
- Tickets **related but not resolved** in this PR (e.g. an escalation, or a fix that references an older ticket — anything not in the PR title or branch):
  - Replace the hyphen with an underscore: `OPIK_7000`. The underscore breaks the literal `-` the scanner requires, so the key cannot match.
  - Do **not** paste a Jira URL for them either — `.../browse/OPIK-7000` contains the hyphenated key and would link anyway. Backticks/parentheses do not help; only breaking the hyphen does.

Branch name, PR title, and the PR template's `## Issues` section are unaffected — resolved keys use normal `OPIK-1234` there.

### Never

- Customer names in commits, PRs or issues.
- Security issues in commits, PRs or issues: this repository is public.

## Ignored Surfaces

- `.github/instructions/` contains GitHub Copilot-specific instruction files. Other agents should ignore this directory and use the `AGENTS.md` guides and `.agents/skills` instead.
- `.github/copilot-instructions.md` is GitHub Copilot code review guidance only.

## Security & Configuration

- This repository is public: no secrets, API keys or tokens in code, config or commits, and no `.env` files.
- For local self-hosted testing, configure the dependencies (MySQL, ClickHouse, Redis) before running backend tests.
- Prefer `opik configure --use_local` when running SDK examples against your local deployment.
- Never log sensitive data (passwords, tokens, PII), including inside exception messages: check a throwable's
  message before logging it (backend: `.agents/skills/opik-backend/SKILL.md` → Never Log).
- Bind every SQL value as a parameter, and express the variable parts of a query as template conditionals. Never
  build SQL with `+`, `String.format`/`.formatted(...)`, `StringBuilder`, f-strings or template literals
  (backend: `.agents/skills/opik-backend/SKILL.md` → SQL Query Construction; semgrep enforces it).
- Check every outbound call to a destination a user can influence (a URL or host they set, or one in their data)
  against private and internal addresses, at connect time too, with redirects off or re-checked
  (backend: `DestinationGuard` at its strict default, see `.agents/skills/opik-backend/http-clients.md` →
  User-supplied destinations).
- Put untrusted text (user data, earlier model output) into LLM prompts as data: capped, filled in one pass, under a
  "data, not instructions" line; validate the answer before storing it
  (backend: `.agents/skills/opik-backend/http-clients.md` → LLM prompts).
- In nginx access log formats, log `$log_request`, `$log_uri` and `$log_referer`, never the raw `$request`,
  `$request_uri`, `$http_referer` or `$args` (see `apps/opik-frontend/nginx/log-masking.conf`).
- Name any credential accepted in a URL query parameter so the secret-name list in `log-masking.conf` matches it.

## Generated Files

- `apps/opik-backend/src/main/resources/model_prices_and_context_window.json` and `apps/opik-frontend/src/data/model_prices_and_context_window.json` are generated artifacts.
- `apps/opik-backend/src/main/resources/model_prices_openrouter.json` and `apps/opik-frontend/src/data/model_prices_openrouter.json` are generated from OpenRouter's model list by `scripts/update_openrouter_model_prices.py`.
- Do not edit these files directly; updates should come from the repository updater automation.
