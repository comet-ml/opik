# Repository Guidelines

## Scope & Inheritance

- This file contains generative UI engine specifics only.
- Follow `../../AGENTS.md` for shared monorepo workflow, PR, and security policy.
- Skill for this folder: `../../.agents/skills/genui/SKILL.md`.

## Project Structure & Module Organization

`sdks/genui` is one npm workspace that builds the engine behind Opik views. A view is model-written HTML, CSS and script `{ type: "html", engine_version, html, inputs, libraries }`; the engine renders it in a sandboxed iframe and gives the authors their guidance. The backend does not depend on the engine.

- `js/src/`: the `opik-genui` npm package, one entry point per file, no index file.
  - `contract.ts`: the HTML contract per `engine_version` (bootstrap, CSP, base stylesheet) in `CONTRACTS`. The bootstrap defines the view's globals: `onViewData`, `onViewTheme` and `opikViewState` (`get`, `set`, `subscribe`), which keeps small UI settings and hands them to the host; `ENGINE_VERSION` is the latest key.
  - `HtmlFrame.tsx`: the iframe host. It speaks the MCP Apps message shapes (initialize, initialized, tool-result for the data, host-context-changed for the theme, size-changed, teardown) and stops a view that navigates away. With `onStateChange` it also speaks the two view-state messages (`opik/notifications/view-state` after initialized and before the data, `opik/notifications/view-state-changed` from the view), sanitises what the view sends and writes at most once per `VIEW_STATE_MIN_INTERVAL_MS`. With `fill` it builds the document with `data-ov-fill` on the root and gives the frame its container's height instead of the content's.
  - `ViewHost.tsx`: the host wrapper. It refuses an unsupported type, `engine_version`, input kind or library, resolves the inputs and loads the declared libraries through the host adapter in parallel and mounts `HtmlFrame`. A new `fetchInput` or `fetchLibrary` identity means fetch again, so a host keeps them stable with `useCallback` and changes them only when it wants new data, such as a new date range; a host that creates them on every render refetches forever. An adapter with `loadState` and `saveState` turns on view state: `loadState` runs once per frame mount, and an error from either is reported once through `onError`.
  - `tokens.ts`: the `--ov-` token values for light and dark, sent to the view on initialize and on every theme change. They follow the Opik DS 2.0 Foundations Figma file (<https://www.figma.com/design/wpk4dnvfUBxXsc8d4jvopv/Opik-DS-2.0--Foundations>): each semantic colour maps to a primitive per mode, as in Figma, and `background/primary` becomes `--ov-background-primary`. Take new values and names from Figma; the font families are not part of it yet.
  - `view.ts`: the view and input types, the areas, the libraries, the size cap, the frame height cap, the view-state limits and `sanitizeViewState`.
  - `guidance.ts`: the authoring prompt per area. The widget area's rules state the dashboard grid (`WIDGET_GRID`: 6 columns, rows of 75 px, at most 12 rows), a copy of `GRID_COLUMNS`, `ROW_HEIGHT` and `MAX_WIDGET_HEIGHT` in `apps/opik-frontend/src/lib/dashboard/layout.ts`.
  - `authoring.ts`: what every host needs around the prompt: the output shape (text and JSON Schema) and the repair prompt.
  - `queries.ts`: the query contract for a widget input and the ClickHouse schema reference. They stay out of `prompt(area)`, so an area with another data source does not inherit SQL rules. Nothing host-specific goes into either file: no tool names, no Ollie or MCP flow. Like `guidance.ts`, neither is an npm entry point: their texts reach authors through the Python package.
  - `styles.css`: the host-side stylesheet for the frame, the loading and the error state, every rule under `.ov-view`.
- `js/libraries/`: one entry per library a view may declare, built into `dist/libraries/<name>.js` as one script that sets its globals. The host fetches the file and the contract inlines it after the bootstrap, only for a view that declares it. `vega` bundles Vega, Vega-Lite and vega-embed; `table` is `opikTable`, our own renderer on TanStack table-core, styled with the tokens to match Opik's tables, which remembers its sort and column widths through `opikViewState` and takes the height of its element: with a height the rows scroll under a fixed header, without one the table is as tall as its rows. It never looks at the rest of the view; the author's CSS gives the element its height.
- `js/scripts/`: `emit.ts` writes `python/src/opik_genui/data/` (`engine.json`, `prompt-<area>.txt`, `output-shape.txt`, `repair.txt`, `query-contract.txt`, `schema-clickhouse-core.txt`, `schema-clickhouse-extended.txt`); `licenses.ts` writes `dist/libraries/<name>.licenses.txt`, the licences of every package a library bundle contains; `smoke.ts` is the test suite.
- `python/`: the `opik-genui` Python package: `__version__`, `ENGINE_VERSION`, `AREAS`, `LIBRARIES`, `MAX_HTML_LENGTH`, `MAX_VIEW_STATE_LENGTH`, `MAX_VIEW_STATE_KEYS`, `VIEW_STATE_MIN_INTERVAL_MS`, `TOKENS`, `prompt(area)`, `OUTPUT_SHAPE`, `OUTPUT_SCHEMA`, `SUMMARY_MAX_LENGTH`, `repair_prompt(html, error)`, `QUERY_CONTRACT` and `CLICKHOUSE_SCHEMA` with its two parts `CLICKHOUSE_SCHEMA_CORE` and `CLICKHOUSE_SCHEMA_EXTENDED`, read from `python/src/opik_genui/data/` (git-ignored, written by `npm run build`).
- `dev-host/`: a page that renders a fixture view through `ViewHost`, and the browser tests: Playwright specs in `dev-host/tests/`, one file per group, over the `host` fixture in `tests/support/helpers.ts`, with the sample views in `tests/support/views.ts`.

## Build, Test, and Development Commands

Run from `sdks/genui`.

- `npm ci` installs every workspace.
- `npm run build` builds the package (tsup, declarations, stylesheet), emits the Python data and builds the dev host.
- `npm run ci` runs what the `checks` CI job runs: lint, typecheck, build, smoke, Python tests.
- `npm run check` runs smoke and the browser tests (Playwright; install its Chromium once with `npx -w dev-host playwright install chromium`). Run `npm run build` first.
- `npm run lint` runs oxlint and the oxfmt check; `npm run lint:fix` applies the fixes and formats. The `genui-lint` and `genui-typecheck` pre-commit hooks run them on changed files.
- `npm run dev -w dev-host` serves the dev host on port 5191 to try a view by hand.
- `cd python && uv run pytest` runs the Python tests after `npm run build`; `npm run build:python` builds the package and then the wheel.

## Coding Style & Naming Conventions

- TypeScript, 2-space indentation, double quotes, no code comments.
- Nothing in `js/src/` imports from `apps/` or from outside `js/src/`.
- CSS classes carry the `ov-` prefix and every host rule sits under `.ov-view`; tokens carry the `--ov-` prefix. Host CSS uses the tokens too, never literal colours or sizes.

## Testing Guidelines

- `js/scripts/smoke.ts`: one `[name, boolean]` check per behaviour, run without a browser.
- `dev-host/tests/`: data delivery, theme switch, frame height, the forbidden paths (parent access, cookies, WebRTC in the view's window, eval, fetch, images from the network), self-navigation to another origin, script errors and their limit, a large view, an unknown `engine_version`, a chart from the `vega` library, a table from the `table` library, a table's paging, number and cost formatting, URLs as plain text, column resize and fill, and view state: a table's sort, page size and column widths come back on a new render, nothing is stored without an adapter, invalid state and floods are refused, a nested frame cannot write, a view round-trips a value through `opikViewState`, and stored state over the limits is not used.
- `python/tests/`: the Python package reads what `npm run build` emitted.

## The HTML contract

- `engine_version` is the version of the HTML contract a view was written against. It is an integer, sent by the author and stored with every version.
- A change a stored view could notice is a new contract: what the bootstrap already does, the CSP, the base stylesheet, the message shapes, the `onViewData` and `onViewTheme` callbacks or the meaning of a token name. Add `CONTRACTS[n + 1]` next to the existing ones and leave the old ones as they are; `ENGINE_VERSION` follows. Stored views are never migrated.
- Not a new contract: a new token, a new token value, a change to the guidance, a host-side change in `HtmlFrame.tsx`, `ViewHost.tsx` or `styles.css` that keeps the messages the same.
- Not a new contract either: `data-ov-fill` on the document root, which a host adds only when it asks for `fill`; the default document stays byte-identical: `smoke: a fill document differs from the default only by the data-ov-fill root attribute`.
- Not a new contract either: an addition to the bootstrap that a stored view cannot notice, such as a new global or a new message. View state joined v1 this way: `opikViewState` and its two messages, `opik/notifications/view-state` and `opik/notifications/view-state-changed`. A stored view never calls `opikViewState`, so it renders as before. A host without a state adapter sends nothing and ignores the view's messages; the view then keeps its state in memory only. A view that uses an addition needs a host whose engine has it, so hosts upgrade before authors, in the release order below.
- A new contract ships in an engine release. The Opik frontend moves to it first, then Ollie and opik-mcp, each by upgrading its pin of the packages.

## Release

- Both packages are published by the Opik release: `release.yaml` calls `.github/workflows/genui_publish.yml`, which builds the tag once and publishes `opik-genui` to npm and then to PyPI with the Opik version. A failed publish fails the release, as for the SDKs.
- The same workflow runs by hand ("Run workflow" on `main`): with `is_release` and the version of a release that already happened it re-publishes that version; without `is_release` it builds and checks the branch it is started from, proves the PyPI registration and uploads nothing.
- `js/package.json` is the only version source. The build writes it into `engine.json`, the Python package reads it from there, and the wheel build fails on data built for another version. The release commits the new version to `main`; do not edit it.
- Auth is trusted publishing (OIDC), and the two registries match a different file. npm matches the workflow that starts the run: `release-wrapper-release-n-deploy.yml` for a release and `genui_publish.yml` for a manual run, both registered. PyPI matches the workflow that contains the job, `genui_publish.yml`, in both cases. Renaming either file breaks that publish until the registration is changed. The release checks the PyPI registration before it tags; npm has no such check.
- The Opik frontend pins a released version in `apps/opik-frontend/package.json`, so an engine change reaches the Opik UI in two steps: the engine change merges and is released, then the frontend pin moves to that version. Bump it with `npm install opik-genui@<version> --save-exact` in `apps/opik-frontend`: its `.npmrc` exempts `opik-genui` from the 7-day `min-release-age` (`min-release-age-exclude[]=opik-genui`), so a fresh release resolves, while the engine's own dependencies still wait the 7 days.
- Local development does not wait for a release: `scripts/dev-runner.sh` builds this checkout's engine, links `js/` over `apps/opik-frontend/node_modules/opik-genui` and runs `npm run dev -w opik-genui`, which rebuilds `dist/` on every change (`js/scripts/dev.ts`); the dev server then reloads the page. `GENUI_LINK=false` keeps the pinned package, and a frontend `npm install` or `npm ci` restores it. CI and the Docker image always use the pin, so frontend code that needs an unreleased engine change fails there until the pin moves. Never commit a tarball or a `file:` dependency.
- Ollie and opik-mcp are other repositories and cannot link this checkout, so local work against an unreleased engine goes through packages: `npm run pack:local` here builds both and writes `local-packages/opik-genui-<version>.tgz` (npm) and `local-packages/opik_genui-<version>-py3-none-any.whl` (PyPI). The folder is git-ignored and rewritten on every run. A consumer installs from it without touching a tracked file: `npm install --no-save <opik>/sdks/genui/local-packages/opik-genui-*.tgz` and `uv pip install --reinstall <opik>/sdks/genui/local-packages/opik_genui-*.whl`. Rerun `pack:local` and reinstall after every engine change; the packages carry the version in `js/package.json`, which a released version may share, so say which `opik` commit they were built from. Each consumer documents where it installs them (Ollie: `docs/generative-ui/plans/engine-dependency.md`).
- A version cannot be published twice. A replayed release or a rerun skips a package that is already on its registry.
- What ships: `js/package.json` `files` and `exports` for npm, `python/pyproject.toml` for PyPI. A new entry point or library needs an `exports` entry; a library bundle ships with its licences file.

## Areas

- An area is where a view is shown, such as `widget`, a dashboard grid cell. It is fixed when the view is created, and each area gets its own authoring prompt from `prompt(area)`.
- The sandbox, data, style and size rules in `guidance.ts` are the same for every area, because the sandbox is the same. An area only sets the target sentence (where the view sits and how wide it is) in `AREA_TARGETS` and the rules that apply to that area alone in `AREA_RULES`, such as the widget's KPI recipe.
- To add an area:
  - add it to `AREAS` in `js/src/view.ts`;
  - add its target in `AREA_TARGETS` and its own rules, if any, in `AREA_RULES` in `js/src/guidance.ts`;
  - add the value to the backend `ViewArea` enum and run `mvn -q test-compile -DskipTests` in `apps/opik-backend`;
  - update the `AREAS` assertion in `python/tests/test_api.py`.
- `npm run build` then writes `prompt-<area>.txt`, Python `prompt(area)` picks it up, and the smoke checks run on every area's prompt.

## Invariants (a red check here is a contract, not a flake)

- `js/src/` imports nothing from Opik: `smoke: no imports from outside the package`.
- A view runs in `sandbox="allow-scripts"` under `default-src 'none'` without `unsafe-eval`, images only from `data:` and `blob:`: `smoke: view CSP allows no network`, `smoke: view CSP allows no eval`, `smoke: frame is sandboxed to scripts only`, `check: forbidden paths stay closed`, `check: no request leaves the view`.
- A view that navigates itself sends nothing out, because the host page limits `frame-src` (or `child-src`) to its own origins; the view's sandbox and CSP do not cover navigation. Every page that mounts `HtmlFrame` sets it, the dev host with `frame-src 'self'`: `check: self-navigation is stopped`, `check: self-navigation sends nothing out`.
- The host accepts messages only from its own iframe window, and the view only from its parent: `smoke: bootstrap checks the message source`, `check: a state message from a nested frame is ignored`.
- The bootstrap drops a notification it does not know, so a newer host can talk to an older view: `smoke: the bootstrap ignores unknown notifications`. It takes the saved state once and sends changes back: `smoke: the bootstrap restores the saved state once, keeping what the view already set`, `smoke: the bootstrap sends a state change to the host`.
- View state is untrusted. The host sanitises it on write and on load, keeps it to `MAX_VIEW_STATE_LENGTH` characters and `MAX_VIEW_STATE_KEYS` keys per view, writes at most once per `VIEW_STATE_MIN_INTERVAL_MS`, never renders or evaluates it; the view cannot name where it is stored: `smoke: sanitizeViewState …`, `check: a view cannot store invalid state or write faster than the rate limit`.
- Contracts are numbered from 1 without gaps and an unknown `engine_version`, including an inherited object key, renders the error state naming it: `smoke: contracts are numbered from 1 without gaps`, `smoke: inherited object keys are not engine versions`, `check: unknown engine version shows the error state`.
- Light and dark define the same tokens and the guidance lists all of them: `smoke: light and dark define the same tokens`, `smoke: prompt lists every token`.
- The query contract and the schema reference follow the backend: the result column, the placeholders and their replacement in `DashboardWidgetQueryService`, the limits and allowed tables in `provision_agent_insights_readonly_user.sh` and `FreeFormSqlQueryService`, the columns in the ClickHouse migrations. Change them together.
- `MAX_HTML_LENGTH` in `js/src/view.ts` equals `ViewVersion.MAX_HTML_LENGTH` in the backend, which enforces it on save.

## Agent Contribution Workflow

- This module is part of the Opik monorepo; follow the shared workflow in `../../AGENTS.md#agent-contribution-workflow`.
- Run `npm run ci` before requesting review; `npm run check` for changes to the iframe host or the contract.

## Commit & Pull Request Guidelines

- Follow shared commit/PR policy in `../../AGENTS.md`.
- Use `[SDK]` as the component tag.

## Security & Configuration Tips

- Follow shared security policy in `../../AGENTS.md`.
- The engine never evaluates strings as code, never loads from the network and never renders data as HTML in the host page. Model-written code is contained by the sandbox, not validated.
- Accepted gaps: CPU is not isolated, and WebRTC is disabled only in the view's own window, so a frame nested inside the view can still open a peer connection. The upgrade path for both is a separate sandbox origin.
