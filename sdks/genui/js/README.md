# opik-genui

The engine behind [Opik](https://github.com/comet-ml/opik) views. A view is HTML, CSS and script written by a model; it carries no data and declares inputs that the host resolves. This package renders a view in a sandboxed iframe, the same way in every host.

```
npm install opik-genui
```

React 19 is a peer dependency. The version of this package is the Opik release it shipped with.

## Usage

```tsx
import { useCallback, useMemo } from "react";
import { ViewHost, type HostAdapter } from "opik-genui/ViewHost";
import type { Library, View, ViewInput } from "opik-genui/view";
import "opik-genui/styles.css";

function SavedView({ view }: { view: View }) {
  const fetchInput = useCallback(
    (name: string, input: ViewInput) => loadRows(input.query_id),
    [],
  );
  const fetchLibrary = useCallback(
    (name: Library) => fetch(`/assets/genui/${name}.js`).then((r) => r.text()),
    [],
  );
  const adapter = useMemo<HostAdapter>(
    () => ({ fetchInput, fetchLibrary, theme: "light" }),
    [fetchInput, fetchLibrary],
  );
  return <ViewHost view={view} adapter={adapter} />;
}
```

Keep `fetchInput` and `fetchLibrary` stable: a new function identity means fetch again.

### View state

A view can remember small UI settings, such as a selected tab, between visits through `opikViewState`; a table drawn with `opikTable` keeps its sort and column widths the same way. The view cannot use browser storage itself, so it hands the state to the host. Give the adapter `loadState` and `saveState`, both or neither; without them the view keeps its state in memory only.

```tsx
const adapter: HostAdapter = {
  fetchInput,
  fetchLibrary,
  theme,
  loadState: () => savedState,
  saveState: (state) => save(state),
};
```

Where the state lives is the host's choice; the view never sees it. Opik saves it in the dashboard widget's config, the Ollie console keeps it in memory for the life of the chat view. `ViewHost` calls `loadState` once per frame mount. `HtmlFrame` validates every state the view sends with `sanitizeViewState`, keeps it to `MAX_VIEW_STATE_LENGTH` characters and `MAX_VIEW_STATE_KEYS` keys and writes at most once per `VIEW_STATE_MIN_INTERVAL_MS`.

### Filling a fixed-height box

A host that gives the view a box of fixed height, such as a dashboard cell, sets `fill: true` on the adapter. The frame then takes the box's height and the document root carries `data-ov-fill`; nothing else in the document changes and no message is sent. The view scrolls inside the frame; the guidance for the widget area tells the author to fill the box when the attribute is there. An `opikTable` takes the height of its element, so a view that gives the element the box's height gets a table that scrolls inside it with its header in view. The box must have a definite height.

## Entry points

| Import                          | What it is                                                                                                                                                                                                                |
| ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `opik-genui/ViewHost`           | The host component. It refuses a view it cannot render, resolves the inputs, loads the declared libraries and mounts the frame.                                                                                           |
| `opik-genui/HtmlFrame`          | The iframe host on its own, for a caller that already has the data.                                                                                                                                                       |
| `opik-genui/contract`           | The HTML contract per `engine_version` and `ENGINE_VERSION`, the latest one.                                                                                                                                              |
| `opik-genui/tokens`             | The `--ov-` token values for light and dark.                                                                                                                                                                              |
| `opik-genui/view`               | The view and input types, the areas, the libraries, the size caps, the view-state limits and `sanitizeViewState`.                                                                                                         |
| `opik-genui/styles.css`         | The host-side stylesheet.                                                                                                                                                                                                 |
| `opik-genui/libraries/vega.js`  | Vega, Vega-Lite and Vega-Embed as one script, for a view that declares the `vega` library. Serve the file from your own origin and return its text from `fetchLibrary`.                                                   |
| `opik-genui/libraries/table.js` | `opikTable`, an Opik-styled table on TanStack table-core, for a view that declares the `table` library. It remembers its sort and column widths through the view state. Served the same way.                              |

## Requirements for the host page

- Limit `frame-src` (or `child-src`) in the page's Content Security Policy to your own origins. A view that navigates itself is stopped by the host page, not by the view's sandbox.
- A library bundle contains third-party code. Its licences are in `opik-genui/libraries/<name>.licenses.txt`; ship that file with the bundle.

## Licence

Apache-2.0. Authoring guidance for the model that writes the views is in the Python package of the same name.
