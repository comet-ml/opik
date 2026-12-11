# Skills Index

Domain-specific agent skills for the Opik monorepo. Each skill provides patterns, conventions, and guidance for a specific area of the codebase.

| Skill | Path | Description |
|-------|------|-------------|
| add-code-quality-hook | `add-code-quality-hook/` | Recipe for wiring a new linter into Opik's unified `🐙 Code Quality` pipeline (pre-commit + CI). Use when adding a pre-commit-driven linter — enumerates every file that must change, the non-obvious gotchas (mandatory explicit `files:`, blank-description trap, `TOOLCHAIN_BY_ID`/`TYPED_IDS`), the fix-vs-suppress policy, and the verification loop. |
| analytics-instrumentation | `analytics-instrumentation/` | Add analytics events to Opik features. Use when wiring PostHog events on the frontend or backend for product analytics tracking. |
| debugging-e2e-tests | `debugging-e2e-tests/` | Investigate a failed Opik E2E test and propose a fix (read-only). Use when a test goes red in CI, a TestOps launch, or locally — gathers the trace + history, classifies regression vs. flake, proposes a fix. |
| diagram-generation | `diagram-generation/` | Generate self-contained HTML architecture diagrams. Use when creating visual diagrams for PRs, task plans, or architectural explanations. |
| documentation | `documentation/` | Feature documentation and release notes patterns. Use when documenting changes, writing PR descriptions, or preparing releases. |
| explore-feature | `explore-feature/` | Plans an e2e test for a change a developer just made. Use when a developer wants an e2e test covering a change they just made — e.g. "explore this feature", "add a test for my PR", "cover the feature in PR #7303", "test my branch". Reads a… |
| genui | `genui/` | Generative UI engine patterns for Opik. Use when working in `sdks/genui`, on the iframe host, the HTML contract, the tokens, the authoring guidance or the engine version. |
| local-dev | `local-dev/` | Local development environment setup and commands. Use when helping with dev server, Docker, or local testing. |
| metrics-instrumentation | `metrics-instrumentation/` | Instrument an opik-backend workflow with operational OpenTelemetry metrics and a flow-ordered Grafana dashboard. Use when a pipeline is a black box and you need per-stage throughput/latency/error visibility plus a per-customer drill. Distinct from analytics-instrumentation (PostHog product events). |
| opik-backend | `opik-backend/` | Java backend patterns for Opik. Use when working in `apps/opik-backend`, designing APIs, database operations, or services. |
| opik-design | `opik-design/` | UX and interaction patterns for Opik. Use when building or changing any UI in `apps/opik-frontend`, or any generated view. |
| opik-external-integrations | `opik-external-integrations/` | Build an Opik integration that lives outside this repo — a standalone `opik-*` package or Opik support contributed into a third-party project (LiteLLM, Dify, …). Activates only for external-repo targets. |
| opik-frontend | `opik-frontend/` | React frontend patterns for Opik. Use when working in `apps/opik-frontend`, on components, state, or data fetching. |
| opik-integrations | `opik-integrations/` | Build, update, test, and document Opik SDK integrations (Python & TypeScript) that ship under `sdks/`. Runs a questionnaire-first, autonomous workflow: investigate → design → implement → verify via the Opik MCP → test → document → report. |
| playwright-pom-discovery | `playwright-pom-discovery/` | Choose stable selectors against the live UI when building a Page Object Model for the E2E suite (`tests_end_to_end/e2e/pom/`). Used as the discovery sub-step by `writing-e2e-tests`. |
| python-sdk | `python-sdk/` | Python SDK patterns for Opik. Use when working in `sdks/python`, on SDK APIs, integrations, or message processing. |
| query-performance | `query-performance/` | Validate what a ClickHouse query actually costs before merging it — at production scale through read-only environment access, or on a revived Testcontainers dataset extrapolated to 20k/500k/1M entities. Use when a DAO query changes, when an endpoint is slow, or when a reviewer asks "what does this cost at scale". |
| reactive-threading | `reactive-threading/` | Put every step of a backend Reactor chain on the right thread, and prove it. Use when writing or reviewing a Mono/Flux in apps/opik-backend that calls ClickHouse, Redis, MySQL, S3 or an HTTP client, serializes a batch, streams a response, or runs in a job or subscriber. |
| typescript-sdk | `typescript-sdk/` | TypeScript SDK patterns for Opik. Use when working in `sdks/typescript`. |
| write-docs | `write-docs/` | Authoring Fern MDX documentation pages for the Opik docs site, plus release-note and changelog routing. Use when writing or updating pages under apps/opik-documentation/documentation/fern/, drafting PR descriptions, or picking the right… |
| writing-e2e-tests | `writing-e2e-tests/` | Add an end-to-end test for an Opik feature in `tests_end_to_end/e2e/`. Use when a developer wants to write a test for a feature, page, or branch — runs the full loop: analyze, explore the live UI, write the POM + spec, and run it locally until green. |
| writing-visual-tests | `writing-visual-tests/` | Add a screenshot-comparison test in `tests_end_to_end/visual-tests/`. Use when a developer wants a visual regression test for a page or panel — covers the page-object pattern, deterministic seeding, unique screenshot naming, per-test masking, and the local generate-baseline/stress-test loop. |

## Workflows (run by name)

These skills run only when you ask for them by name: `/create-pr` in Claude Code and Cursor, `$create-pr` in Codex. `disable-model-invocation: true` in the frontmatter, and `agents/openai.yaml` for Codex, keep agents from starting them on their own.
`pr-description-sync` is a shared step the PR workflows call after a push.

| Skill | Path | Description |
|-------|------|-------------|
| add-e2e-test | `add-e2e-test/` | Add a Playwright end-to-end test for an Opik feature in tests_end_to_end/e2e: analyze the feature, explore the live UI, write the page object and spec, and run it locally until it passes. |
| address-github-pr-comments | `address-github-pr-comments/` | Fetch the open GitHub PR for the current branch, list the review comments not yet addressed, and propose how to address or close each one. |
| analyze-sentry-issue | `analyze-sentry-issue/` | Triage a Sentry issue end to end through the Sentry MCP: aggregate its events, find the emitting code, diagnose the root cause and observability gaps, and propose fixes. |
| build-opik-external-integration | `build-opik-external-integration/` | Start building or updating an Opik integration that lives outside this repo (a standalone opik-* package or Opik support in a third-party project); collects the inputs, then runs the opik-external-integrations skill. |
| build-opik-integration | `build-opik-integration/` | Start building or updating an Opik SDK integration (Python or TypeScript) inside this repo; collects the inputs, then runs the opik-integrations skill. |
| create-and-run-tests | `create-and-run-tests/` | Write tests for new or changed code and run only the relevant ones (new, updated or affected). |
| create-initiative-epic | `create-initiative-epic/` | Create a quarterly pillar Epic in Jira for a strategic initiative, built from Notion PRDs and Figma designs. |
| create-jira-ticket | `create-jira-ticket/` | Create a Jira ticket in the OPIK project following the standard template. |
| create-pr | `create-pr/` | Create a GitHub pull request for the current branch with the Jira link, quality checks and the PR template filled in. |
| generate-code-review-slack-command | `generate-code-review-slack-command/` | Generate a copyable Slack message for #code-review from the current branch's PR: Jira ticket, test environment link and per-component summaries. |
| investigate-e2e-failure | `investigate-e2e-failure/` | Investigate a failed Opik E2E test (read-only): gather the trace, error and history, classify it as regression, flake or environment/selector drift, and propose a fix. |
| review-github-pr | `review-github-pr/` | Review an Opik GitHub PR (number, URL or the current branch's): fetch the diff, review it, present findings, and post the comments the user approves. |
| send-code-review-slack | `send-code-review-slack/` | Post a #code-review Slack message for the current branch's PR with the Jira ticket, test environment link and per-component summaries. |
| share-diagram | `share-diagram/` | Generate a self-contained HTML architecture diagram from the current branch's diff and Jira ticket. |
| share-progress-in-jira | `share-progress-in-jira/` | Summarize the current branch's changes since main and add them as a progress comment on its Jira ticket. |
| work-on-github-issue | `work-on-github-issue/` | Fetch a GitHub issue by link, build its full context, produce an implementation plan and optionally implement it. |
| work-on-jira-ticket | `work-on-jira-ticket/` | Fetch a Jira ticket by link, build its full context, produce an implementation plan and optionally implement it. |

Each skill directory contains a `SKILL.md` entry point plus supporting documents (testing, code quality, patterns, etc.).
