# GenUI Engine Testing

Run from `sdks/genui` after `npm ci`.

## Smoke suite (`js/scripts/smoke.ts`)

`npm run smoke -w opik-genui`, a few seconds, no browser. One `[name, boolean]` check per behaviour: the contract document and its CSP, the iframe host rendered with `renderToString`, the host wrapper's refusals, the tokens and the guidance. It runs the bootstrap in a `node:vm` context to prove it ignores unknown notifications, restores saved state and sends a state change, and covers `sanitizeViewState` and the table guidance. Docs cite a check as `smoke:` followed by its name, so keep names stable.

## Browser tests (`dev-host/tests/`)

`npm run build`, then `npm run check -w dev-host` (Playwright Test; install its Chromium once with `npx -w dev-host playwright install chromium`). The specs live in `dev-host/tests/`, one file per group (`sandbox`, `frame`, `libraries`, `table`, `state`), each test on its own page through the `host` fixture in `tests/support/helpers.ts`, with the sample views in `tests/support/views.ts` (`open`, `render`, `renderAgain`, `inView`, `errors`, the request log), which also fails a test on an unexpected console error. `playwright.config.ts` starts `vite preview` on the dev host; `npx -w dev-host playwright test table state` or `-g "<name>"` runs a subset, and a failure leaves a trace and a screenshot in `dev-host/test-results/` (git-ignored). Assertions wait with `expect.poll` or locator assertions instead of fixed sleeps. Test names are the check names the docs cite as `check:`, so keep them stable. It renders `dev-host/fixtures/cost.json`, then replaces the html through the editor to probe the sandbox: parent access, cookies, WebRTC, `eval`, `fetch` and a network image must stay closed, self-navigation must be stopped and a script error must reach the host. A view that declares `vega` must draw a chart, and one that declares `table` must draw a table, sort it, write a markup-looking value as text, page by 100 rows, keep long ids and leading zeros as text, round costs to cents (a zero cost is $0.00, a missing or non-numeric one -), sit in a rounded bordered frame with a white header, leave URLs as plain text and resize a column by drag. With `&fill` the dev host gives the frame a 320 px box and marks the document `data-ov-fill`: a table whose element is given the box's height, alone or under a title, scrolls inside it with its header in view; one whose element has no height is as tall as its rows and the view scrolls as a whole. With `&state` in the hash the dev host gives the adapter `loadState`/`saveState` over a variable in memory (`window.savedViewState`) and counts writes in `window.stateWrites`: a table's sort, page size and column widths must come back when the view renders again, nothing may be stored without it, invalid state, floods and messages from a nested frame must not be written, and a view must round-trip a value through `opikViewState` while `localStorage` stays closed inside the view. A view is loaded from the URL with `#load=<json of { view, data, theme }>`. `#frame` mounts `HtmlFrame` directly, driven by `window.setFrame({ html, engineVersion })`, to check in-place re-renders, a remount after an unsupported version and recovery from a stop.

## Python tests (`python/tests/`)

`npm run build`, then `cd python && uv sync && uv run pytest`. They read the files `npm run build` emitted into `python/src/opik_genui/data/`; `python/tests/conftest.py` stops with a message when that folder is empty.

## CI (`.github/workflows/genui_tests.yml`)

- `checks`: `npm ci`, `npm run ci` (lint, typecheck, build, smoke, Python tests), then `npm run build:python`.
- `browser`: `npm ci`, Playwright's Chromium, `npm run build`, `npm run check -w dev-host`; on a failure the traces in `dev-host/test-results/` are uploaded as an artifact.
