import { test, expect, type Page, type Locator } from '@playwright/test';

/**
 * Where to send the pointer to get it off a hover target inside the panel.
 *
 * Hard left of the viewport: the trace panel is a right-hand sheet, so nothing
 * it renders — including a tooltip anchored to one of its cells — reaches this
 * far, whatever side Radix chose to open on. Deliberately not (0, 0), which is
 * the corner of the app nav and raises a tooltip of its own.
 */
const PANEL_POINTER_PARK = { x: 4, y: 300 } as const;

const escapeForRegExp = (literal: string): string =>
  literal.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

export class TracePanelPage {
  constructor(
    private readonly page: Page,
    private readonly traceId: string,
  ) {}

  async waitForFullyLoaded(): Promise<void> {
    return test.step(`Wait for trace panel ${this.traceId} to load`, async () => {
      await this.page.waitForURL((url) => url.searchParams.get('trace') === this.traceId);
      await this.closeButton.waitFor({ state: 'visible', timeout: 30_000 });
      await this.page.getByTestId('data-viewer-created-at').waitFor({ state: 'visible', timeout: 30_000 });
    });
  }

  /** Root locator for the side-panel content, scoped to the panel testid. */
  get root(): Locator {
    return this.page.getByTestId('traces');
  }

  get closeButton(): Locator {
    return this.root.getByRole('button', { name: 'Close' });
  }

  get inputSection(): Locator {
    return this.root.getByRole('button', { name: 'Input', expanded: true });
  }

  get outputSection(): Locator {
    return this.root.getByRole('button', { name: 'Output', expanded: true });
  }

  /**
   * A collapsible section header, whatever its state — the counterpart to
   * {@link inputSection} and {@link outputSection}, which bake `expanded: true`
   * into the locator and so cannot express "this section is collapsed".
   *
   * Matched on the accessible name, exactly: the shared `CodeBlock` renders
   * every section identically and only the title tells them apart, and a
   * substring match would let `Input` also address a future `Input schema`.
   * The locator is left strict rather than reduced with `.first()`, so a title
   * that stops being unique fails loudly instead of testing whichever section
   * the DOM happened to put first.
   */
  sectionHeader(title: string): Locator {
    return this.root.getByRole('button', { name: title, exact: true });
  }

  /**
   * Click a section header and wait for its own `aria-expanded` to flip.
   *
   * Gated on the flip rather than on the body appearing: a collapsed section's
   * body is hidden with a class, not unmounted, so "the content is in the DOM"
   * is true in both states and would make the wait a no-op.
   */
  async toggleSection(title: string): Promise<void> {
    return test.step(`Toggle the ${title} section`, async () => {
      const header = this.sectionHeader(title);
      const wasExpanded = (await header.getAttribute('aria-expanded')) === 'true';
      await header.click();
      await header
        .and(this.root.locator(`[aria-expanded="${wasExpanded ? 'false' : 'true'}"]`))
        .waitFor();
    });
  }

  /** Heading-area locator for the trace name shown in the panel toolbar. */
  traceNameInHeader(name: string): Locator {
    return this.root.getByText(name, { exact: true }).first();
  }

  /** Text matching `Spans (n)` shown above the spans tree. */
  spansCountLabel(n: number): Locator {
    return this.root.getByText(new RegExp(`^Spans\\s*\\(${n}\\)$`)).first();
  }

  // --- The detail toolbar's "Open in Playground" action (opik#8725) ---

  /**
   * The toolbar's always-present "Add to" control.
   *
   * The anchor for every ABSENCE assertion about the toolbar. `TraceDetailsToolbar`
   * renders a `Skeleton` and nothing else while `isLoading`, and only the Play
   * button is conditional on the selection being an LLM span with messages — so
   * "the Play button has count 0" is also true of a toolbar that has not
   * rendered yet. Waiting on this first is what makes the absence a verdict.
   */
  get toolbarAddToButton(): Locator {
    return this.root.getByRole('button', { name: 'Add to' });
  }

  /**
   * The Play ("Open in Playground") toolbar action.
   *
   * By its `aria-label`, which `OpenSpanInPlaygroundButton` sets explicitly —
   * the button renders a bare `lucide-play` icon and its "Open in Playground"
   * text lives in a Radix `TooltipContent`, so the accessible name is the only
   * stable handle and no `data-testid` is needed.
   *
   * Rendered only when the SELECTED entity is an `llm` span whose input
   * `detectLLMMessages` can read (`canOpenSpanInPlayground`), the viewer can use
   * the Playground, and the host does not pass `hideAnnotateActions` — so a
   * caller asserting it is gone wants `toHaveCount(0)` rather than
   * `toBeHidden()`: the two are different claims and only the first is the one
   * this component makes.
   */
  get openInPlaygroundButton(): Locator {
    return this.root.getByRole('button', { name: 'Open in Playground' });
  }

  /**
   * Wait until the toolbar has finished rendering its actions.
   *
   * Resolves on "Add to" rather than on the Play button, so the same wait serves
   * the cases where Play must be absent. The Play button is additionally
   * `disabled` while the provider keys and the model catalog are still loading
   * (`isPendingProviderKeys || isPendingModels`), which is why
   * {@link clickOpenInPlayground} waits for it to be enabled rather than
   * clicking whatever is there.
   */
  async waitForToolbarReady(): Promise<void> {
    return test.step('Wait for the trace panel toolbar actions to render', async () => {
      await expect(
        this.toolbarAddToButton,
        'the toolbar rendered its actions — so a missing Play button is a verdict, not a race',
      ).toHaveCount(1, { timeout: 30_000 });
    });
  }

  /**
   * Press Play, and resolve once the click has been taken.
   *
   * Deliberately does NOT wait for a navigation or for the confirm dialog: which
   * of the two happens is decided by `isPlaygroundEmpty`, and that choice is
   * exactly what the specs using this assert. A caller states its own
   * expectation afterwards.
   *
   * The enabled wait is not optional. The button is `disabled` until the
   * provider keys and the model catalog have loaded, and a click on a disabled
   * button is silently swallowed by Playwright's actionability wait only until
   * the action timeout — after which the failure names the click rather than the
   * catalog.
   */
  async clickOpenInPlayground(): Promise<void> {
    return test.step('Press Open in Playground', async () => {
      const button = this.openInPlaygroundButton;
      await expect(button, 'exactly one Play action in the toolbar').toHaveCount(1);
      await expect(
        button,
        'the Play action is enabled — it stays disabled until the model catalog has loaded',
      ).toBeEnabled({ timeout: 30_000 });
      await button.click();
    });
  }

  /**
   * The "Load span messages" confirmation, by its own title.
   *
   * Raised instead of loading when the Playground already holds work
   * (`isPlaygroundEmpty` false). Scoped by title rather than taken as "the
   * dialog", so a spec asserting it did NOT appear cannot be satisfied by some
   * other dialog being absent.
   */
  get loadSpanConfirmDialog(): Locator {
    return this.page.getByRole('dialog').filter({ hasText: 'Load span messages' });
  }

  /** A node in the span tree, keyed by the span/trace name. */
  spanTreeNode(name: string): Locator {
    return this.root.getByTestId(`trace-tree-node-${name}`);
  }

  /**
   * Wait for the span tree to list every named span, re-issuing the panel's
   * span query if the tree came back empty.
   *
   * The tree is filled by one request — `GET /v1/private/spans?trace_id=…` —
   * and that endpoint is rate limited per workspace (`getSpans:{workspaceId}`).
   * When parallel specs have spent the budget, the panel's own call is shed
   * with a 429, the empty answer is kept, and nothing refetches: the tree
   * renders `Spans (0)` permanently, so a DOM wait of ANY length cannot
   * succeed. Observed on staging for 2.2.136 — a 429 on the panel's spans call
   * while the same spans read back fine through `backendClient.listSpanCosts`,
   * which carries `withRateLimitRetry` for exactly this burst. The browser has
   * no such retry, so the spec supplies it with a reload.
   *
   * This is not a loosened assertion. Every name must still resolve to exactly
   * one node, and the last attempt rethrows the locator's own failure — so a
   * tree that genuinely never lists a seeded span still fails here, with that
   * span named, rather than being reported as a rate limit.
   */
  async waitForSpanTreeNodes(
    names: readonly string[],
    opts: { attempts?: number; timeout?: number } = {},
  ): Promise<void> {
    const attempts = opts.attempts ?? 3;
    const timeout = opts.timeout ?? 20_000;
    return test.step(`Wait for the span tree to list ${names.length} span(s)`, async () => {
      for (let attempt = 1; attempt <= attempts; attempt++) {
        const isLast = attempt === attempts;
        try {
          for (const name of names) {
            await expect(
              this.spanTreeNode(name),
              `the tree lists '${name}' exactly once`,
            ).toHaveCount(1, { timeout: isLast ? timeout + 10_000 : timeout });
          }
          return;
        } catch (error) {
          if (isLast) throw error;
          // The reload re-mounts the panel from the `?trace=` param, so the
          // spans query is issued again rather than read from the cache that
          // holds the shed answer.
          await this.page.reload();
          await this.waitForFullyLoaded();
        }
      }
    });
  }

  /** A node of the agent graph drawn from the trace's `_opik_graph_definition`. */
  agentGraphNode(name: string): Locator {
    return this.root.locator('[data-panel-id="agent-graph"]').getByTestId(`mermaid-node-${name}`);
  }

  /** The expand/collapse toggle within a given tree node. */
  spanTreeToggle(name: string): Locator {
    return this.spanTreeNode(name).getByRole('button', { name: 'Expand or collapse span' });
  }

  /** Collapse a span tree node by clicking its toggle. */
  async collapseSpan(name: string): Promise<void> {
    return test.step(`Collapse span "${name}"`, async () => {
      await this.spanTreeToggle(name).click();
    });
  }

  /** Expand a span tree node by clicking its toggle. */
  async expandSpan(name: string): Promise<void> {
    return test.step(`Expand span "${name}"`, async () => {
      await this.spanTreeToggle(name).click();
    });
  }

  /** Select a span in the tree, opening its detail in the inspect area. */
  async selectSpan(name: string): Promise<void> {
    return test.step(`Select span "${name}"`, async () => {
      await this.spanTreeNode(name).click();
      await this.page.waitForURL((url) => (url.searchParams.get('span') ?? '') !== '');
    });
  }

  /**
   * Select the tree's ROOT node — the trace itself, or the "Missing trace"
   * placeholder that stands in for one that was never received.
   *
   * Not `selectSpan`: `handleRowSelect` maps the root's id back to an EMPTY
   * `span` param (`id === traceId ? "" : id`), so the sibling's wait for a
   * non-empty one can never resolve here. Settled on the param being empty
   * rather than absent, which is the shape the panel writes.
   */
  async selectTraceRoot(name: string): Promise<void> {
    return test.step(`Select the tree root "${name}"`, async () => {
      await this.spanTreeNode(name).click();
      await this.page.waitForURL((url) => (url.searchParams.get('span') ?? '') === '');
    });
  }

  /**
   * Move one row down or up the FLATTENED span tree with the panel's own arrow
   * keys, and answer the `span` param the move landed on.
   *
   * The keyboard rather than the `side-panel-up`/`-down` buttons: both reach the
   * same `verticalNavigation.onChange`, but the hotkey is registered on the
   * document by `ResizableSidePanel` and is the only path that proves the panel
   * is listening at all. Either way the assertion is the param, which is what
   * the inspect area and a reload both key on.
   *
   * Returns `''` for the root, which is how the panel spells "the trace itself
   * is selected" — distinct from a move that did not happen, which the caller
   * tells apart by having asserted where it started.
   */
  async pressTreeArrow(direction: 'down' | 'up'): Promise<string> {
    return test.step(`Press Arrow${direction === 'down' ? 'Down' : 'Up'} in the tree`, async () => {
      const from = new URL(this.page.url()).searchParams.get('span') ?? '';
      await this.page.keyboard.press(direction === 'down' ? 'ArrowDown' : 'ArrowUp');
      await this.page.waitForURL(
        (url) => (url.searchParams.get('span') ?? '') !== from,
        { timeout: 15_000 },
      );
      return new URL(this.page.url()).searchParams.get('span') ?? '';
    });
  }

  // --- The panel's actions menu ---

  /**
   * The panel header's "Actions menu" trigger.
   *
   * Its ABSENCE is a real state, not a missing element: the menu is only
   * rendered when it would hold something (`showExport || showDelete`), so a
   * missing trace with no span selected offers no trigger at all. Addressed by
   * the accessible name its `sr-only` span provides, as the estate's other
   * row-level actions menus are.
   */
  get actionsMenuTrigger(): Locator {
    return this.root.getByRole('button', { name: 'Actions menu' });
  }

  /**
   * The open actions menu itself.
   *
   * Looked up on the page rather than inside {@link root}: Radix renders the
   * menu content in a portal at the end of `<body>`, outside the panel element.
   */
  get actionsMenu(): Locator {
    return this.page.getByRole('menu');
  }

  /** One item of the open actions menu, by its label. Portalled, as above. */
  actionsMenuItem(label: string): Locator {
    return this.page.getByRole('menuitem', { name: label });
  }

  /**
   * Open the actions menu and wait for its content to be on screen.
   *
   * Gated on the MENU, not on the trigger's `aria-expanded`: the open dropdown
   * is a modal layer, so Radix marks everything outside the portal
   * `aria-hidden` — which takes the trigger out of the accessibility tree and
   * makes `getByRole('button', { name: 'Actions menu' })` stop matching while
   * the menu it opened is up. Reading the trigger after the click therefore
   * fails with "element not found" on a perfectly open menu.
   *
   * Deliberately no `closeActionsMenu()`. Escape is handled by the panel's own
   * hotkeys as well as by the dropdown, so dismissing the menu that way closes
   * the whole sheet, and the trigger is not clickable behind the modal layer. A
   * caller that needs the panel back navigates to it again.
   */
  async openActionsMenu(): Promise<void> {
    return test.step('Open the trace panel actions menu', async () => {
      const trigger = this.actionsMenuTrigger;
      await expect(trigger, 'exactly one actions-menu trigger').toHaveCount(1);
      await trigger.click();
      await expect(this.actionsMenu, 'the actions menu is on screen').toBeVisible();
    });
  }

  // --- Span tree shape: depth, and the hidden-spans mode ---

  /**
   * Every rendered span-tree node, as `name -> depth`.
   *
   * Depth is read from the node's inner `div.flex.items-center` `paddingLeft`,
   * divided by `VirtualizedTreeViewer`'s `INDENT_PX` (24). That inner element is
   * the ONLY place the tree expresses depth geometrically: the row element
   * itself is `absolute left-0`, so every node — root, child, grandchild —
   * reports the identical bounding-box `x`, and a spec that measured position
   * would find every node at depth 0 and pass against any tree shape whatsoever.
   *
   * Returned as a map over the whole tree rather than one node at a time so a
   * caller can assert the shape by EXHAUSTION. Checking "the orphan is at the
   * root" alone would pass equally well against a build that had flattened every
   * span to the root, which is the opposite bug.
   *
   * The padding is read as the computed style rather than the inline one, and
   * each value is required to be a whole multiple of the indent: a node whose
   * padding came from somewhere other than its depth would otherwise be
   * silently rounded into a plausible-looking answer.
   *
   * The tree is virtualized, so this reports the nodes currently MOUNTED. Every
   * caller asserts the map whole, which includes its size, so a tree taller than
   * the panel fails loudly here instead of being read as a short tree.
   */
  async spanTreeDepths(): Promise<Record<string, number>> {
    return test.step('Read the depth of every rendered span-tree node', async () => {
      await this.root.locator('[data-testid^="trace-tree-node-"]').first().waitFor();
      // Evaluated against the panel element rather than `document`: the callers
      // compare the depth map WHOLE, so a stale tree still mounted outside this
      // panel would add entries — or overwrite same-named ones — and turn an
      // exact tree-shape assertion into a shape about two trees.
      return this.root.evaluate((root) => {
        // `INDENT_PX` in VirtualizedTreeViewer.tsx.
        const INDENT = 24;
        const depths: Record<string, number> = {};
        const nodes = root.querySelectorAll('[data-testid^="trace-tree-node-"]');
        for (const node of Array.from(nodes)) {
          const name = (node.getAttribute('data-testid') ?? '').replace('trace-tree-node-', '');
          // The node also renders a details pane and a duration timeline whose
          // own paddingLeft is `depth + 1` indents, so the lookup is pinned to
          // exactly one element rather than taking the first that matched: a
          // wrapper acquiring these classes would otherwise shift every depth
          // this method reports by one, plausibly and silently.
          const indented = node.querySelectorAll(':scope > div.flex.items-center');
          if (indented.length !== 1) {
            throw new Error(
              `span-tree node '${name}' has ${indented.length} indented rows, expected 1 — ` +
                'that row is where depth is expressed, so there is nothing unambiguous to measure',
            );
          }
          const padding = parseFloat(window.getComputedStyle(indented[0]).paddingLeft || '0');
          if (!Number.isInteger(padding / INDENT)) {
            throw new Error(
              `span-tree node '${name}' has paddingLeft ${padding}px, which is not a whole ` +
                `multiple of the ${INDENT}px indent — its padding is not coming from its depth`,
            );
          }
          depths[name] = padding / INDENT;
        }
        return depths;
      });
    });
  }

  /**
   * The eye toggle that switches between hiding and showing the spans the SDK
   * marked internal (`HiddenSpansToggle`).
   *
   * Rendered only while the trace actually HAS such a span, which is itself
   * worth asserting — its absence is how "the internal span was never written"
   * looks from the panel.
   *
   * Addressed by the lucide class of the icon it is currently showing, scoped to
   * the panel. The button is icon-only and its tooltip gives it no accessible
   * name, so there is no role/label handle and no `data-testid`; adding one to
   * `HiddenSpansToggle` would be the better answer, but a spec verified against
   * a deployed build cannot depend on an attribute that build does not have. The
   * icon is not an arbitrary structural hook either — `EyeOff` versus `Eye` IS
   * the control's rendered state, so this locator says which mode the panel is
   * in. The estate addresses other icon-only buttons the same way
   * (`compare-experiments.page.ts`, `logs.page.ts`).
   */
  hiddenSpansToggle(state: 'hiding' | 'showing-all'): Locator {
    const icon = state === 'hiding' ? 'lucide-eye-off' : 'lucide-eye';
    return this.root.locator(`button:has(svg.${icon})`);
  }

  /**
   * Click the eye toggle and wait for it to report the mode it was asked for.
   *
   * Gated on the icon flipping rather than on the tree repainting: what the tree
   * then shows is the assertion, and a POM that waited for a particular node
   * count would be deciding the answer before the spec got to it.
   *
   * Asserts the starting state first, so a spec that believed it was in one mode
   * and was in the other fails here rather than inverting every assertion that
   * follows. `lucide-eye-off` is a strict substring of nothing else the panel
   * renders, but the lookup is still pinned to exactly one match: a second
   * icon-only button acquiring an eye would otherwise be clicked at random.
   */
  async setHiddenSpansMode(target: 'hiding' | 'showing-all'): Promise<void> {
    return test.step(`Switch the span tree to ${target}`, async () => {
      const from = target === 'hiding' ? 'showing-all' : 'hiding';
      const trigger = this.hiddenSpansToggle(from);
      await expect(
        trigger,
        `exactly one hidden-spans toggle, currently ${from} — the control only renders ` +
          'while the trace carries a span the SDK marked internal',
      ).toHaveCount(1);
      await trigger.click();
      await expect(
        this.hiddenSpansToggle(target),
        `the toggle reports ${target} after the click`,
      ).toHaveCount(1);
    });
  }

  /** The provider/model chip shown in the inspect header for an LLM span. */
  get spanModelChip(): Locator {
    return this.root.getByTestId('data-viewer-provider-model');
  }

  /** Text within the panel — use to assert token usage / cost values render. */
  panelText(value: string | RegExp): Locator {
    return this.root.getByText(value);
  }

  /**
   * The detail half of the panel — the pane that renders whichever entity is
   * selected in the span tree, as opposed to the tree itself.
   */
  get dataViewer(): Locator {
    return this.root.locator('#data-viewer');
  }

  /**
   * The copy the detail pane shows while the "Missing trace" placeholder is the
   * selected node (opik#9865).
   *
   * Scoped to the data viewer and matched exactly. The pane has three other
   * answers for this slot — a skeleton, the shared empty-state "No Data", and a
   * real `TraceDataViewer` — and all three look equally healthy to a locator
   * that only checked the pane was there, so the sentence itself is the
   * assertion.
   */
  get missingTraceExplanation(): Locator {
    return this.dataViewer.getByText(
      'No trace was received for this trace ID. Select a span to see its details.',
      { exact: true },
    );
  }

  /**
   * The estimated-cost stat in the data viewer's header row, as it is formatted.
   *
   * Scoped to the viewer, not the whole panel: the span tree renders a cost per
   * node too, so a panel-wide lookup matches the tree row and the header both.
   * Exact, not substring: `$3` must not pass for `$30`, and `$6` must not pass
   * for `$6.25`. Whose cost it reads follows the panel's own selection — the
   * trace's rolled-up total while the trace is selected, that span's own once a
   * span is. `TraceStatsDisplay` carries no `data-testid`, so the formatted
   * amount is the handle; adding one is a worthwhile follow-up, but a spec
   * verified against a deployed build cannot depend on an attribute that build
   * does not have.
   */
  estimatedCost(formatted: string): Locator {
    return this.dataViewer.getByText(formatted, { exact: true });
  }

  /**
   * Every dollar amount the data viewer renders, however formatted.
   *
   * The counterpart to {@link estimatedCost} for a span the backend attributed
   * NO cost to. `formatCost` maps a zero or absent cost to its `noValue` dash,
   * and a bare "-" is not a claim worth holding the UI to — it is a default
   * that could reasonably become an em dash, a blank, or a tooltip. What is
   * worth asserting is that no AMOUNT is shown: an unpriced span must not
   * render a figure beside identical siblings that do.
   *
   * Matched on `$` followed by a digit so the `<$0.01` floor marker counts as
   * an amount too — a span rendering the floor marker has been priced, just
   * below the threshold, and must not pass for an unpriced one. Scoped to the
   * data viewer, not the whole panel, for the reason `estimatedCost` is: the
   * span tree renders a cost per node, so a panel-wide lookup would also match
   * the sibling rows.
   */
  get costAmountsInViewer(): Locator {
    return this.dataViewer.getByText(/\$\d/);
  }

  // --- Quick attribute filters (Details tab) ---

  /**
   * A collapsible `CodeBlock` in the data viewer — "Input", "Output",
   * "Metadata", "Token usage" — addressed through its own header button.
   *
   * The block renders no `data-testid`, and its header button is the only
   * labelled thing in it, so the block is reached by walking up from that
   * button to the nearest ancestor that holds CodeMirror's rendered lines.
   * Addressed by that predicate rather than by depth (`ancestor::div[2]`, the
   * button's grandparent today) so a wrapper added or removed between the
   * header row and the block does not silently retarget every attribute
   * lookup below — the same shape `compare-experiments.page.ts` uses to reach
   * a cell's enclosing table. Scoped to the data viewer rather than the page
   * because the Logs chip bar also carries a button called "Metadata", and an
   * unscoped lookup would filter lines inside a chip popover.
   */
  private codeBlock(title: string): Locator {
    return this.dataViewer
      .getByRole('button', { name: title, exact: true })
      .locator('xpath=ancestor::div[.//*[contains(@class, "cm-line")]][1]');
  }

  /**
   * Every line a `CodeBlock` has RENDERED, in order, indentation kept.
   *
   * For a section whose whole payload is the subject — not one attribute of it.
   * `attributeLine` below addresses a single leaf by key, which is the right
   * handle for "this attribute is filterable"; it cannot say that a section
   * rendered its own values AND nothing else, which is what a payload landing
   * in the wrong field, or arriving empty, actually looks like.
   *
   * Leading whitespace is preserved because it carries the nesting in the
   * default YAML mode: `content: x` at depth 4 and at depth 0 are different
   * claims about the payload. Trailing whitespace is trimmed, and the blank
   * lines CodeMirror pads its viewport with are dropped — neither is something
   * a reader sees, and `innerText` reports them inconsistently.
   *
   * CodeMirror only keeps the lines near the viewport in the DOM, so this is
   * the whole payload only for one short enough to render at once. A caller
   * asserting an exhaustive list must keep its seed small for that reason; a
   * large one wants `attributeLine`.
   */
  async codeBlockLines(title: string): Promise<string[]> {
    return test.step(`Read the rendered lines of the ${title} section`, async () => {
      const lines = await this.codeBlock(title).locator('.cm-line').allInnerTexts();
      return lines.map((line) => line.replace(/\s+$/, '')).filter((line) => line !== '');
    });
  }

  /**
   * One rendered attribute line inside a `CodeBlock`.
   *
   * Metadata renders as YAML (no `prettifyConfig`, so the mode defaults to
   * yaml and is not persisted), which makes a leaf line read `key: value`. The
   * key is anchored to the start of the line so `provider:` cannot be matched
   * by a line for `providers:` or by one whose VALUE happens to contain the
   * word — the distinction between those two keys is exactly what the filter
   * resolver turns on.
   */
  attributeLine(blockTitle: string, key: string): Locator {
    return this.codeBlock(blockTitle)
      .locator('.cm-line')
      .filter({ hasText: new RegExp(`^\\s*${escapeForRegExp(key)}:`) });
  }

  /**
   * The quick-filter icon on an attribute line, if the attribute has one.
   *
   * Rendered by a CodeMirror widget as a `role="button"` span whose
   * `aria-label` is the action's current label — which is the point: the label
   * changes to "Filter in Spans table" when the filter would be applied to a
   * table other than the one on screen, so it is both the handle and a thing
   * worth asserting. Absent entirely when the attribute cannot be filtered.
   */
  quickFilterButton(blockTitle: string, key: string): Locator {
    return this.attributeLine(blockTitle, key).getByRole('button');
  }

  /**
   * Click an attribute's quick-filter icon.
   *
   * The widget acts on `mousedown` (it must, to beat CodeMirror's own
   * selection handling), which Playwright's `click()` dispatches — so this is
   * an ordinary click and not a dispatched event.
   */
  async applyQuickFilter(blockTitle: string, key: string): Promise<void> {
    return test.step(`Quick-filter on the "${key}" attribute of ${blockTitle}`, async () => {
      const button = this.quickFilterButton(blockTitle, key);
      await expect(button, `quick-filter icon for "${key}"`).toHaveCount(1);
      await button.click();
    });
  }

  // --- Attachments ---

  /**
   * The "Attachments" collapsible section header.
   *
   * The section renders nothing at all when the trace carries no media, so its
   * presence is itself an assertion and not just a scoping step.
   */
  get attachmentsSection(): Locator {
    return this.root.getByRole('button', { name: 'Attachments' });
  }

  /**
   * One attachment thumbnail, addressed by the download link it stamps with its
   * own file name.
   *
   * By name rather than by position: the list is re-sorted by media type before
   * it renders (`ATTACHMENT_ORDER_MAP`), so the upload order is not the display
   * order and any index-based locator would be asserting on the sort instead of
   * on the attachment. `download="<file name>"` is the one attribute unique to
   * a single thumbnail — a thumbnail carries no `data-testid`, and its visible
   * label is plain text that a matching input/output payload could also
   * produce. The link only *becomes visible* on hover, so assert on its count,
   * not its visibility; `attachmentLabel` covers what the user actually sees.
   */
  attachmentThumbnail(fileName: string): Locator {
    return this.root.locator(`a[download="${fileName}"]`);
  }

  /** The file name as the thumbnail renders it. */
  attachmentLabel(fileName: string): Locator {
    return this.root.getByText(fileName, { exact: true });
  }

  /**
   * One attachment's tile.
   *
   * `AttachmentThumbnail` renders an `<img>` for a media type it classified as
   * IMAGE and a lucide icon for everything else, and the two never coexist — so
   * telling those branches apart needs a scope that is exactly one tile.
   *
   * Scoped by the download link that carries the file name, which is the only
   * attribute unique to a single tile (see `attachmentThumbnail`). The `div.group`
   * outer selector is a CSS class rather than a `data-testid` because the tile
   * has none, and these specs run against a pre-built deployment where an
   * attribute added alongside them would not exist. `group` is load-bearing
   * rather than cosmetic — the hover controls key off it via `group-hover:` — and
   * every caller asserts a count, so a structural change fails loudly instead of
   * silently widening the scope.
   */
  private attachmentTile(fileName: string): Locator {
    return this.root
      .locator('div.group')
      .filter({ has: this.page.locator(`a[download="${fileName}"]`) });
  }

  /**
   * The `<img>` preview for one attachment — present only for an IMAGE type.
   *
   * Addressed by `alt`, which `AttachmentThumbnail` sets to the file name, so
   * this is an identity match and not a positional one.
   */
  attachmentImage(fileName: string): Locator {
    return this.root.locator(`img[alt="${fileName}"]`);
  }

  /**
   * Every attachment preview the panel rendered as an image.
   *
   * A DIRECT child of the tile, which is what makes this "classified as IMAGE"
   * rather than "has a picture in it somewhere": the IMAGE branch renders its
   * `<img>` straight into the tile, while the VIDEO branch renders a
   * `VideoThumbnail` whose poster `<img>` sits one container deeper. A
   * descendant selector would count a video's poster as an image and quietly
   * satisfy a count that is meant to exclude it.
   */
  get attachmentImages(): Locator {
    return this.root.locator('div.group > img');
  }

  /**
   * The generic file icon one attachment fell back to.
   *
   * `lucide-file` exactly, not a prefix match: `lucide-file-text`,
   * `lucide-file-image` and friends are separate class tokens for the PDF, TEXT,
   * AUDIO and VIDEO branches, and a spec that accepted any of them would stop
   * distinguishing "classified as OTHER" from "classified as something else that
   * also is not an image".
   */
  attachmentGenericIcon(fileName: string): Locator {
    return this.attachmentTile(fileName).locator('svg.lucide-file');
  }

  /**
   * The attachment rendered a real, decoded picture.
   *
   * `naturalWidth` rather than visibility: a broken `<img>` is still visible, so
   * visibility alone would pass for a tile whose source never loaded.
   */
  async expectAttachmentDecodes(fileName: string): Promise<void> {
    return test.step(`${fileName} renders a decoded image`, async () => {
      const image = this.attachmentImage(fileName);
      await expect(image, `exactly one <img> for ${fileName}`).toHaveCount(1);
      // Lazy-loaded: an `<img>` that never entered the viewport reports
      // naturalWidth 0 whether or not its source is good.
      await image.scrollIntoViewIfNeeded();
      await expect
        .poll(async () => image.evaluate((img) => (img as HTMLImageElement).naturalWidth), {
          message: `naturalWidth of the ${fileName} preview`,
        })
        .toBeGreaterThan(0);
    });
  }

  /**
   * Opens one attachment's preview dialog by clicking its tile, and returns the
   * dialog. `AttachmentPreviewDialog` titles itself with the file name, which
   * is what scopes the returned locator to this attachment's dialog.
   */
  async openAttachmentPreview(fileName: string): Promise<Locator> {
    return test.step(`Open the preview of ${fileName}`, async () => {
      await this.attachmentTile(fileName).click();
      const dialog = this.page.getByRole('dialog', { name: fileName });
      await expect(dialog, `preview dialog for ${fileName}`).toBeVisible();
      return dialog;
    });
  }

  /** Opens the Attachments section if it is collapsed. Idempotent. */
  async openAttachments(): Promise<void> {
    return test.step('Open the Attachments section', async () => {
      const header = this.attachmentsSection;
      await header.waitFor({ state: 'visible', timeout: 30_000 });
      if ((await header.getAttribute('aria-expanded')) !== 'true') {
        await header.click();
      }
    });
  }

  // --- Tags ---

  get addTagButton(): Locator {
    return this.root.getByTestId('add-tag-button');
  }

  /** A rendered tag chip matching the given tag text. */
  tagChip(tag: string): Locator {
    return this.root.getByText(tag, { exact: true });
  }

  /** Add a tag via the add-tag popover input. */
  async addTag(tag: string): Promise<void> {
    return test.step(`Add tag "${tag}"`, async () => {
      await this.addTagButton.click();
      const input = this.page.getByPlaceholder('New tag');
      await input.waitFor({ state: 'visible' });
      await input.fill(tag);
      await input.press('Enter');
      await this.page.keyboard.press('Escape');
    });
  }

  // --- Annotate panel: manual feedback scores ---

  /** Open the Annotate panel section. Idempotent. */
  async openAnnotate(): Promise<void> {
    return test.step('Open Annotate panel', async () => {
      await this.root.getByRole('button', { name: /Annotate/ }).click();
      await this.page.waitForURL((url) => url.searchParams.get('lastSection') === 'annotate');
    });
  }

  /** The annotate score row for a named feedback definition. */
  annotateScoreRow(definitionName: string): Locator {
    return this.root.getByTestId(`annotate-score-row-${definitionName}`);
  }

  // --- Annotate panel: comments ---

  /**
   * The "Add a comment..." composer in the Annotate panel's Comments section.
   *
   * Addressed by its placeholder: `CommentsSection` renders the textarea
   * through `UserCommentForm.TextareaField` with no test id and no label, and
   * the placeholder is the only stable handle it exposes.
   */
  get commentComposer(): Locator {
    return this.root.getByPlaceholder('Add a comment...');
  }

  /**
   * Write a comment and submit it, resolving once it is on screen.
   *
   * The submit control carries the accessible name "Approve edit comment" in
   * both the add and edit modes — `UserCommentForm.SubmitButton` uses the one
   * sr-only string for each — so the name is matched rather than the icon, and
   * it is scoped to the composer's own form so an existing comment's edit
   * button cannot be clicked instead.
   *
   * Waits for the posted comment to render rather than for the click: the
   * write is a mutation whose result arrives asynchronously, and a caller that
   * read straight after would race it.
   */
  async addComment(text: string): Promise<void> {
    return test.step(`Add the comment "${text}"`, async () => {
      const composer = this.commentComposer;
      await composer.waitFor({ state: 'visible' });
      await composer.fill(text);
      // The submit is disabled until the form is valid AND dirty, so a failure
      // to reach an enabled button means the text never registered — worth
      // failing on here rather than on the absent comment later.
      const submit = this.root
        .locator('form')
        .filter({ has: this.page.getByPlaceholder('Add a comment...') })
        .getByRole('button', { name: 'Approve edit comment' });
      await expect(submit, 'the comment submit button is enabled once text is typed').toBeEnabled();
      await submit.click();
      await expect(this.commentText(text), `the posted comment "${text}"`).toBeVisible();
    });
  }

  /** A posted comment in the Annotate panel, by its exact text. */
  commentText(text: string): Locator {
    return this.root.getByText(text, { exact: true });
  }

  /** Set (or change) the numeric value in a named annotate score row. */
  async setAnnotateScore(definitionName: string, value: number): Promise<void> {
    return test.step(`Set ${definitionName} score to ${value}`, async () => {
      const input = this.annotateScoreRow(definitionName).getByTestId('annotate-score-input');
      await input.fill(String(value));
      // The score input debounces; blur to flush the write.
      await input.blur();
    });
  }

  /**
   * The reason textarea for a named annotate score. Disabled until a score is set.
   * Sits in a grid cell that is a sibling of the score-input cell (the one carrying
   * the row testid), not a descendant — so it's scoped to the panel root, same as
   * the score's "Clear score" button.
   */
  annotateReasonInput(definitionName: string): Locator {
    return this.root.getByTestId(`annotate-score-reason-${definitionName}`);
  }

  /** Set (or change) the reason text in a named annotate score row. Requires a score to be set first. */
  async setAnnotateReason(definitionName: string, reason: string): Promise<void> {
    return test.step(`Set ${definitionName} reason to "${reason}"`, async () => {
      const input = this.annotateReasonInput(definitionName);
      await input.fill(reason);
      // The reason input debounces; blur to flush the write.
      await input.blur();
    });
  }

  /**
   * The "Clear score" button belonging to a named annotate score row.
   *
   * `AnnotateRow` is a fragment in a three-column grid — label cell, value cell
   * (the one carrying the row testid), clear cell — so the button is the row's
   * SIBLING and not its descendant, and there is no per-row element to scope to.
   * Hence the structural step: the clear cell is the element immediately after
   * the testid'd value cell. A `data-testid="annotate-score-clear-<name>"` on
   * the button would replace this; it cannot be added from here, because this
   * suite's QA branch is not allowed to touch `apps/opik-frontend/`.
   *
   * Addressed per row rather than panel-wide on purpose. The button renders for
   * EVERY row whose value is non-empty, so a panel-wide locator is unambiguous
   * only while exactly one definition holds a score — true of the two specs
   * that first used this, and not something a caller should have to know.
   */
  annotateClearScoreButton(definitionName: string): Locator {
    return this.annotateScoreRow(definitionName)
      .locator('xpath=following-sibling::div[1]')
      .getByRole('button', { name: 'Clear score' });
  }

  /**
   * Clear the score in a named annotate score row.
   *
   * Asserts the button resolved to exactly one element before clicking it: the
   * locator walks the grid structurally (see {@link annotateClearScoreButton}),
   * so a layout change that made it match two cells — or none — must fail here
   * naming the score, rather than clearing whichever score came first.
   */
  async clearAnnotateScore(definitionName: string): Promise<void> {
    return test.step(`Clear ${definitionName} score`, async () => {
      const clear = this.annotateClearScoreButton(definitionName);
      await expect(
        clear,
        `exactly one "Clear score" button belongs to the '${definitionName}' row`,
      ).toHaveCount(1);
      await clear.click();
    });
  }

  /** A rendered feedback score tag matching the given score name. */
  feedbackScoreTag(scoreName: string): Locator {
    return this.root
      .getByTestId('feedback-score-tag')
      .filter({ has: this.page.getByTestId('feedback-score-tag-label').filter({ hasText: scoreName }) });
  }

  /** Read the value rendered on a feedback score tag by score name. */
  async readFeedbackScoreTagValue(scoreName: string): Promise<string> {
    const tag = this.feedbackScoreTag(scoreName);
    await tag.waitFor({ state: 'visible' });
    return (await tag.getByTestId('feedback-score-tag-value').textContent())?.trim() ?? '';
  }

  /** Rendered input text inside the panel's Details tab. */
  inputValue(value: string): Locator {
    return this.root.getByText(value, { exact: true }).first();
  }

  /** Rendered output text inside the panel's Details tab. */
  outputValue(value: string): Locator {
    return this.root.getByText(value, { exact: true }).first();
  }

  async close(): Promise<void> {
    return test.step('Close trace panel', async () => {
      await this.closeButton.click();
      await this.page.waitForURL((url) => !url.searchParams.get('trace'));
    });
  }

  /**
   * The panel's own next/previous-row control, which walks the table behind it.
   *
   * Two selectors, because the builds disagree and both are live targets for
   * this suite. The OSS panel renders an icon-only button carrying
   * `data-testid="side-panel-next"` and no accessible name — its label lives in
   * a tooltip, which contributes nothing to the a11y tree. The cloud build
   * renders a labelled button ("Next", plus a hotkey chip) and does not carry
   * the testid. Neither locator alone resolves on both, and preferring the
   * testid while silently having no fallback is how a cloud run spends its
   * whole action budget waiting for an element that build never renders.
   */
  rowNavButton(direction: 'next' | 'previous'): Locator {
    const label = direction === 'next' ? /^Next\b/ : /^Previous\b/;
    return this.root
      .getByTestId(`side-panel-${direction}`)
      .or(this.root.getByRole('button', { name: label }));
  }

  /**
   * Move to the adjacent table row using the panel's own arrows, and answer a
   * page object for whichever trace it landed on.
   *
   * This, rather than navigating to the next trace's URL: the panel stays
   * mounted across a row change and resets its per-node state from the id
   * alone, so a reload would answer a question nobody asked. Which trace is
   * adjacent depends on the table's sort, so the id is read back from the URL
   * instead of assumed.
   */
  async goToAdjacentRow(direction: 'next' | 'previous'): Promise<TracePanelPage> {
    return test.step(`Move to the ${direction} trace row`, async () => {
      await this.rowNavButton(direction).click();
      await this.page.waitForURL((url) => {
        const shown = url.searchParams.get('trace') ?? '';
        return shown !== '' && shown !== this.traceId;
      });
      const shown = new URL(this.page.url()).searchParams.get('trace') as string;
      const panel = new TracePanelPage(this.page, shown);
      await panel.waitForFullyLoaded();
      return panel;
    });
  }

  /**
   * The collapsible Error section header. Matched on its accessible name rather
   * than a testid: the shared CodeBlock renders every section the same way, and
   * only the title distinguishes them.
   */
  get errorSection(): Locator {
    return this.root.getByRole('button', { name: /^Error$/ });
  }

  /** Expand the Error section. */
  async expandError(): Promise<void> {
    return test.step('Expand the Error section', async () => {
      await this.errorSection.click();
      await this.errorSection.and(this.root.locator('[aria-expanded="true"]')).waitFor();
    });
  }

  /** Collapse the Error section. */
  async collapseError(): Promise<void> {
    return test.step('Collapse the Error section', async () => {
      await this.errorSection.click();
      await this.errorSection.and(this.root.locator('[aria-expanded="false"]')).waitFor();
    });
  }

  /** The `Fix via MCP` pill, shown once the user opens the error. */
  get mcpHintButton(): Locator {
    return this.root.getByTestId('mcp-hint-button');
  }

  /** Portalled, so it is looked up on the page rather than inside the panel. */
  get mcpHintPopover(): Locator {
    return this.page.getByTestId('mcp-hint-popover');
  }

  /** The hint fades in, so give the animation a moment to land. */
  async waitForMcpHint(): Promise<void> {
    return test.step('Wait for the MCP hint to appear', async () => {
      await this.mcpHintButton.waitFor({ state: 'visible', timeout: 5_000 });
    });
  }

  /** Opens the hint popover by hovering the pill, as a user would. */
  async openMcpHintPopover(): Promise<void> {
    return test.step('Open the MCP hint popover', async () => {
      await this.mcpHintButton.hover();
      await this.mcpHintPopover.waitFor({ state: 'visible' });
    });
  }

  /**
   * Wait until the hint pill has stopped moving.
   *
   * The pill fades and slides in from a few pixels above its resting spot,
   * after a delay held at the animation's first frame. Playwright calls it
   * visible as soon as it has a non-empty box — which is true throughout that
   * slide — so anything measuring its position has to wait for the box itself
   * to settle. Two consecutive equal reads, not a timeout: the animation's
   * duration is a stylesheet value this has no business encoding.
   */
  async waitForMcpHintSettled(): Promise<void> {
    return test.step('Wait for the MCP hint pill to settle', async () => {
      await this.waitForMcpHint();
      let previousTop: number | null = null;
      await expect
        .poll(
          async () => {
            const box = await this.mcpHintButton.boundingBox();
            const top = box?.y ?? null;
            const settled = top !== null && top === previousTop;
            previousTop = top;
            return settled;
          },
          { message: 'the MCP hint pill should stop moving', timeout: 10_000 },
        )
        .toBe(true);
    });
  }

  /**
   * The "Search" control of one section header — the icon that opens the
   * section's find box.
   *
   * Addressed by its accessible name, which is what `CodeBlockSearch` gives it;
   * there is no `data-testid` on this build, and adding one would leave the spec
   * unrunnable against every deployment that predates it. Scoped to the
   * section's own header row (the button's parent element) so it cannot resolve
   * to a sibling section's icon.
   */
  /**
   * A marker string rendered inside ONE named section's own body.
   *
   * Scoped to the section rather than to the whole panel, which is the entire
   * point: a payload that landed in the wrong field, or one field's content
   * leaking into another, renders the marker somewhere in the panel either way.
   *
   * `xpath=../..` and not `xpath=..`, which is the hop `sectionSearchButton`
   * takes: `CodeBlock` puts the header button and the mode/search/copy controls
   * in one row div, and the BODY in a sibling of that row. So the row is enough
   * to reach the Search icon and one level short of reaching the content.
   * `CodeBlock` accepts a `testId` but `DetailsTab` passes none, so the two hops
   * are the only handle on the section until the FE grows one.
   *
   * Substring, not exact: the marker is one scalar of a payload the viewer
   * pretty-prints, so the rendered node carries the YAML/JSON punctuation around
   * it. Callers should put the marker at the TOP of the payload — the body is a
   * CodeMirror editor and renders the lines in view, so a marker buried under a
   * megabyte of filler is not guaranteed to be in the DOM at all.
   */
  sectionText(title: string, marker: string): Locator {
    return this.sectionHeader(title).locator('xpath=../..').getByText(marker);
  }

  sectionSearchButton(title: string): Locator {
    return this.sectionHeader(title)
      .locator('xpath=..')
      .getByRole('button', { name: 'Search', exact: true });
  }

  /** The find box a section's Search icon opens. */
  sectionSearchInput(title: string): Locator {
    return this.sectionHeader(title).locator('xpath=..').getByPlaceholder('Search...');
  }

  /**
   * The element the browser would actually deliver a click at `(x, y)` to,
   * as a short descriptor: `TAG[data-testid]`, or `TAG[aria-label]` when the
   * element has no testid.
   *
   * `document.elementFromPoint` rather than a Playwright click, because a click
   * that lands on the wrong element reports as an actionability timeout — the
   * right outcome, but it names Playwright's own machinery instead of naming
   * the element that took the click. The descriptor walks up from the hit node
   * to the nearest labelled ancestor, since the topmost element under a pointer
   * is usually an unlabelled `<svg>` inside the control.
   */
  async hitTargetAt(x: number, y: number): Promise<string | null> {
    return this.page.evaluate(
      ([px, py]) => {
        const hit = document.elementFromPoint(px, py);
        if (!hit) return null;
        const labelled = hit.closest('[data-testid], [aria-label]');
        const target = labelled ?? hit;
        const label = target.getAttribute('data-testid') ?? target.getAttribute('aria-label') ?? '';
        return `${target.tagName}[${label}]`;
      },
      [x, y],
    );
  }

  /**
   * Scroll the data viewer's own overflow container to `top`, clamped to what
   * it can actually reach, and answer the scrollTop it ended at.
   *
   * The container is found by walking up from the section header to the nearest
   * scrollable ancestor rather than by selector: it carries neither a testid nor
   * a stable class, and the alternative — a structural path down from the
   * resizable panel — would break on any wrapper added between the two.
   */
  async scrollDataViewerTo(sectionTitle: string, top: number): Promise<number> {
    return test.step(`Scroll the trace panel to ${Math.round(top)}px`, async () => {
      const reached = await this.sectionHeader(sectionTitle).evaluate((element, requested) => {
        let node: Element | null = element.parentElement;
        while (node) {
          const overflowY = getComputedStyle(node).overflowY;
          if (/(auto|scroll)/.test(overflowY) && node.scrollHeight > node.clientHeight) {
            node.scrollTop = Math.max(0, Math.min(requested, node.scrollHeight - node.clientHeight));
            return node.scrollTop;
          }
          node = node.parentElement;
        }
        return null;
      }, top);

      if (reached === null) {
        throw new Error(
          'TracePanelPage.scrollDataViewerTo: the trace panel has no scrollable ancestor — ' +
            'the seeded trace is not tall enough to overflow the viewer.',
        );
      }
      return reached;
    });
  }

  // --- Details tab ---

  /**
   * The Details tab trigger.
   *
   * Unlike {@link messagesTab}, this one is unconditional — `TraceDataViewer`
   * renders it for every node — so its presence asserts nothing. What it is for
   * is reaching the tab when it is NOT the default: `detectLLMMessages` claiming
   * a node makes Messages the default, and Details is then one click away.
   */
  get detailsTab(): Locator {
    return this.root.getByRole('tab', { name: 'Details' });
  }

  /**
   * The Details tab's panel.
   *
   * Scoped for the reason {@link messagesTabPanel} is: Radix mounts only the
   * selected tab's content, and the two tabs render the same `input`/`output`
   * fields, so an unscoped text assertion cannot say which one drew it.
   */
  get detailsTabPanel(): Locator {
    return this.root.getByRole('tabpanel', { name: 'Details' });
  }

  /**
   * Switch to the Details tab, and wait for a section of it to be on screen.
   *
   * Idempotent: clicking the trigger of the already-selected tab is a no-op in
   * Radix, so a caller does not have to know which tab the panel opened on.
   *
   * Gated on the Input section being ENABLED, not merely present. For a span
   * whose input and output arrive on a second request
   * (`isSpanInputOutputLoading`), `DetailsTab` renders a placeholder
   * `CollapsibleSection` with the same title and a spinner for a body — so a
   * wait for the header's visibility resolves on the skeleton, and the caller's
   * first content assertion races the real `CodeBlock`. The placeholder is the
   * one that carries `aria-disabled`, which is therefore the handle on "the
   * payload has landed".
   */
  async openDetailsTab(): Promise<void> {
    return test.step('Open the Details tab', async () => {
      await this.detailsTab.click();
      await expect(this.detailsTab, 'the Details tab is selected').toHaveAttribute(
        'aria-selected',
        'true',
      );
      await expect(
        this.sectionHeader('Input'),
        "the Details tab's Input section is past its loading placeholder",
      ).not.toHaveAttribute('aria-disabled', 'true', { timeout: 30_000 });
    });
  }

  // --- Messages tab ---

  /**
   * The Messages tab trigger.
   *
   * Rendered only when `detectLLMMessages` claims the selected node's input or
   * output and rejects neither, so its presence is an assertion in its own
   * right and not just a step on the way to the panel.
   */
  get messagesTab(): Locator {
    return this.root.getByRole('tab', { name: 'Messages' });
  }

  /**
   * The Messages tab's panel.
   *
   * Radix mounts only the selected tab's content, so scoping to this keeps an
   * assertion off the raw JSON the Details tab renders for the same fields —
   * which would match every text marker whether or not the Messages tab ever
   * rendered them.
   */
  get messagesTabPanel(): Locator {
    return this.root.getByRole('tabpanel', { name: 'Messages' });
  }

  /** The header of one rendered conversation turn, by role. */
  messageRole(role: 'System' | 'User' | 'Assistant'): Locator {
    return this.messagesTabPanel.getByRole('heading', { name: role, exact: true });
  }

  /**
   * The body of one rendered conversation turn, by role.
   *
   * The accordion content Radix labels from its trigger, whose accessible name
   * is just the role for every message the OpenAI mapper produces — only a
   * `tool` turn carries a second label, and that one is not addressed here.
   */
  messageBody(role: 'System' | 'User' | 'Assistant'): Locator {
    return this.messagesTabPanel.getByRole('region', { name: role, exact: true });
  }

  /**
   * The rendered markdown container inside a turn's body.
   *
   * `comet-markdown` is a class rather than a testid because `MarkdownPreview`
   * stamps it on *both* branches it can take — the `ReactMarkdown` one and the
   * plain `<div class="comet-markdown whitespace-pre-wrap">` it falls back to
   * when `isStringMarkdown` says no. Matching the class is therefore the one
   * handle that resolves whichever branch rendered, which is what lets a spec
   * assert *which* branch it got; the same reason `compare-experiments.page.ts`
   * and `playground.page.ts` address it this way.
   */
  messageMarkdown(role: 'System' | 'User' | 'Assistant'): Locator {
    return this.messageBody(role).locator('.comet-markdown');
  }

  /** Locator for the Feedback scores tab inside the panel. */
  get feedbackScoresTab(): Locator {
    return this.root.getByRole('tab', { name: 'Feedback scores' });
  }

  /** Locator for the Feedback scores tab panel content (the table area). */
  get feedbackScoresTabPanel(): Locator {
    return this.root.getByRole('tabpanel', { name: 'Feedback scores' });
  }

  /** Switches to the Feedback scores tab. Idempotent if already selected. */
  async openFeedbackScoresTab(): Promise<void> {
    await this.feedbackScoresTab.click();
    await this.feedbackScoresTabPanel.waitFor({ state: 'visible' });
  }

  /**
   * Row in the Trace scores table matching the given score name. The Key cell
   * truncates long names with CSS ellipsis, so the accessible name reads as
   * "cuj-..." rather than the full string; matching by `hasText` against the
   * row's DOM text content (which preserves the full name) is reliable across
   * panel widths.
   */
  feedbackScoreRow(scoreName: string): Locator {
    return this.feedbackScoresTabPanel.getByRole('row').filter({ hasText: scoreName });
  }

  /**
   * Every score table rendered on the Feedback scores tab.
   *
   * The tab renders a "Trace scores" table, and a second "Span scores" one when
   * the trace's spans carry scores of their own. Neither is labelled in the DOM,
   * so a spec that means "the trace's own scores" and wants an exhaustive row
   * assertion should assert this is exactly 1 first — otherwise the row
   * locators below silently range over both tables' rows.
   */
  feedbackScoreTables(): Locator {
    return this.feedbackScoresTabPanel.getByRole('table');
  }

  /**
   * Every data row on the Feedback scores tab, for counting.
   *
   * `[data-row-id]` is what makes this the rows and not the header: the shared
   * `DataTable` stamps it on body rows only.
   */
  feedbackScoreRows(): Locator {
    return this.feedbackScoresTabPanel.locator('tbody tr[data-row-id]');
  }

  /**
   * The row for one score, addressed by identity rather than by text.
   *
   * This table's row id IS the score name, so the attribute match is exact —
   * unlike {@link feedbackScoreRow}'s `hasText`, which also matches a score
   * whose name merely contains this one.
   */
  feedbackScoreRowByName(scoreName: string): Locator {
    return this.feedbackScoresTabPanel.locator(
      `tbody tr[data-row-id="${scoreName}"]`,
    );
  }

  /** The Score cell of one row — `<rowId>_value`, the cell id `DataTable` stamps. */
  feedbackScoreValueCell(scoreName: string): Locator {
    return this.feedbackScoresTabPanel.locator(
      `td[data-cell-id="${scoreName}_value"]`,
    );
  }

  /**
   * The Reason cell of one row — `<rowId>_reason`, the sibling of
   * {@link feedbackScoreValueCell}. `reason` is the column id
   * `FeedbackScoreTableColumns.REASON` declares, so this is stable against the
   * column reordering the Reason/Score/Author columns are configurable for.
   *
   * The cell itself only ever shows ONE line: its `<span>` carries `truncate`,
   * which is `white-space: nowrap` plus an ellipsis. The full reason lives in
   * the hover tooltip — see {@link feedbackScoreReasonTooltipText}.
   */
  feedbackScoreReasonCell(scoreName: string): Locator {
    return this.feedbackScoresTabPanel.locator(
      `td[data-cell-id="${scoreName}_reason"]`,
    );
  }

  /**
   * Hover a score's Reason cell and read back the tooltip's RENDERED text.
   *
   * `innerText` rather than `textContent` is the whole point of this method.
   * `textContent` returns the source string, so it reports a `\n` the browser
   * may have collapsed to a space and a caller asserting on it would pass
   * whatever the CSS did. `innerText` is defined over the rendered text and
   * applies white-space processing, so the line breaks it returns are the line
   * breaks a reader sees — which is the only way to tell
   * `whitespace-pre-line` from `white-space: normal` without reaching into the
   * class attribute of the element under test.
   *
   * The returned string is the WHOLE tooltip, header included: it opens with an
   * `author (value) <time ago>` row whose parts are separate block-level boxes,
   * so how many `innerText` lines they occupy is a layout detail no caller
   * should depend on. The reason is always the tail, so assert on it from the
   * END of the string rather than by dropping a fixed number of leading lines.
   *
   * Radix portals the content out of the panel, so the tooltip cannot be found
   * by descending from the cell. It is resolved through `aria-describedby`
   * instead of by a page-scoped `getByRole('tooltip')`, which is what
   * `PlaygroundPage.outputErrorTooltipText` does: that page has one tooltip at a
   * time, this table has one per row, and reading whichever is open the instant
   * a second cell is hovered is a race — the previous row's tooltip is still
   * closing, and taking `.first()` would read the wrong reason and still pass
   * shape checks. Radix stamps the open content's id on its own trigger, so
   * this always reads the tooltip belonging to the cell just hovered.
   *
   * The span, not the cell, is what gets hovered: the span is the trigger Radix
   * wrapped, and for a short reason it covers only part of a wide cell, so
   * hovering the cell's centre can miss it entirely.
   */
  async feedbackScoreReasonTooltipText(scoreName: string): Promise<string> {
    return test.step(`hover the reason for "${scoreName}" and read its tooltip`, async () => {
      // Park the pointer and let any previous row's tooltip close first. This
      // is not tidiness: the open content is a real box laid out next to its
      // own cell, it keeps its pointer events, and it covers the neighbouring
      // rows — so hovering a second reason without closing the first fails as
      // "subtree intercepts pointer events", not as a wrong read.
      //
      // `steps` is load-bearing, and this is the whole reason the parking move
      // exists as its own line rather than a bare `mouse.move`. Radix keeps
      // hoverable tooltip content open across a "grace area" between trigger
      // and content, and it only reconsiders on a pointermove it actually
      // observes. A default single-step move teleports the cursor and the
      // tooltip stays open (`data-state="delayed-open"`) indefinitely, however
      // far away it lands — so the wait below would never resolve.
      //
      // The wait is scoped to THIS table's reason cells rather than to
      // `getByRole('tooltip')` at page scope: the parking position is over the
      // app nav, which raises a tooltip of its own, and waiting for zero
      // tooltips anywhere would never resolve.
      await this.page.mouse.move(PANEL_POINTER_PARK.x, PANEL_POINTER_PARK.y, { steps: 12 });
      await expect(
        this.feedbackScoresTabPanel.locator('td[data-cell-id$="_reason"] [aria-describedby]'),
        'no reason tooltip left open by a previous hover',
      ).toHaveCount(0);

      const trigger = this.feedbackScoreReasonCell(scoreName).locator('span').first();
      await trigger.hover();

      // `aria-describedby` is present only while the content is open, so this
      // is also the wait for the tooltip's open timer.
      await expect(trigger, 'the reason cell raised its tooltip').toHaveAttribute(
        'aria-describedby',
        /.+/,
        { timeout: 10_000 },
      );
      const contentId = await trigger.getAttribute('aria-describedby');
      // Attribute-matched rather than `#id`: Radix ids look like `radix-:r7:`,
      // and the colons are not valid in a CSS id selector.
      const tooltip = this.page.locator(`[id="${contentId}"]`);
      await expect(tooltip).toBeVisible({ timeout: 10_000 });
      return (await tooltip.innerText()).trim();
    });
  }

  /**
   * Read the numeric value rendered in the Score column for the given score name.
   * Requires the Feedback scores tab to be open (call openFeedbackScoresTab first).
   * Throws if the row doesn't exist or the cell isn't a parseable number.
   */
  async readFeedbackScoreValue(scoreName: string): Promise<number> {
    const row = this.feedbackScoreRow(scoreName);
    await row.waitFor({ state: 'visible' });
    // Columns are: Key | Score | Reason | <actions>
    const cellText = (await row.getByRole('cell').nth(1).textContent()) ?? '';
    const parsed = Number(cellText.trim());
    if (Number.isNaN(parsed)) {
      throw new Error(
        `TracePanelPage.readFeedbackScoreValue: cell text "${cellText}" for score "${scoreName}" is not a number`,
      );
    }
    return parsed;
  }
}
