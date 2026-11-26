# GenUI Engine Testing

Run from `sdks/genui` after `npm ci`.

## Smoke suite (`js/scripts/smoke.ts`)

`npm run smoke -w opik-genui`, a few seconds, no browser. One `[name, boolean]` check per behaviour: the contract document and its CSP, the iframe host rendered with `renderToString`, the host wrapper's refusals, the tokens and the guidance. It runs the bootstrap in a `node:vm` context to prove it ignores unknown notifications, restores saved state and sends a state change, and covers `sanitizeViewState` and the table guidance. Docs cite a check as `smoke:` followed by its name, so keep names stable.

## Browser check (`dev-host/check.mjs`)

`npm run build`, then `npm run check -w dev-host`. `check.mjs` is the runner; the checks live in `dev-host/checks/`, one file per group (`sandbox`, `libraries`, `table`, `state`, `frame`) over the helpers in `harness.mjs`. Each group loads its own page and runs in its own `try`, so `npm run check -w dev-host -- table state` runs only those groups and a group that throws does not stop the others. It starts `vite preview` on the dev host, drives Chrome through `puppeteer-core` (Chrome from `CHROME`, otherwise Chrome for Testing that `scripts/chrome.mjs` downloads once), saves screenshots into `dev-host/screenshots/` (git-ignored) and exits non-zero on a failed check or an unexpected console error. It renders `dev-host/fixtures/cost.json`, then replaces the html through the editor to probe the sandbox: parent access, cookies, WebRTC, `eval`, `fetch` and a network image must stay closed, self-navigation must be stopped and a script error must reach the host. A view that declares `vega` must draw a chart, and one that declares `table` must draw a table, sort it, write a markup-looking value as text, page by 100 rows, keep long ids and leading zeros as text, round costs to cents (a zero cost is $0.00, a missing or non-numeric one -), sit in a rounded bordered frame with a white header, leave URLs as plain text and resize a column by drag. With `&fill` the dev host gives the frame a 320 px box and marks the document `data-ov-fill`: a table whose element is given the box's height, alone or under a title, scrolls inside it with its header in view; one whose element has no height is as tall as its rows and the view scrolls as a whole. With `&state` in the hash the dev host gives the adapter `loadState`/`saveState` over a variable in memory (`window.savedViewState`) and counts writes in `window.stateWrites`: a table's sort, page size and column widths must come back when the view renders again, nothing may be stored without it, invalid state, floods and messages from a nested frame must not be written, and a view must round-trip a value through `opikViewState` while `localStorage` stays closed inside the view. A view is loaded from the URL with `#load=<json of { view, data, theme }>`. `#frame` mounts `HtmlFrame` directly, driven by `window.setFrame({ html, engineVersion })`, to check in-place re-renders, a remount after an unsupported version and recovery from a stop.

## Python tests (`python/tests/`)

`npm run build`, then `cd python && uv sync && uv run pytest`. They read the files `npm run build` emitted into `python/src/opik_genui/data/`; `python/tests/conftest.py` stops with a message when that folder is empty.

## CI (`.github/workflows/genui_tests.yml`)

- `checks`: `npm ci`, `npm run ci` (lint, typecheck, build, smoke, Python tests), then `npm run build:python`.
- `browser`: `npm ci`, `npm run build`, `npm run check -w dev-host` against the runner's Chrome.
