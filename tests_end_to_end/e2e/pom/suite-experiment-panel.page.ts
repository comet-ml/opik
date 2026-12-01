import { expect, test, type Locator, type Page } from '@playwright/test';
import { loadEnvConfig } from '../config/env.config';
import {
  codeLines,
  expectNoHiddenKeysHint,
  messageRoleHeadings,
  rawToggle,
  readCodeLines,
  readHiddenKeysHint,
  type RawToggleLabel,
} from './experiment-messages-viewer';

/**
 * One resizable column of the suite sidebar, named by what heads it.
 *
 * `'context'` is the "Item context" pane holding the DATASET ITEM's data;
 * `{ experimentName }` is the run column for that experiment. Named rather than
 * indexed because the whole point of several assertions below is that one column
 * is empty while the other is not, and a positional lookup would make "the run
 * column rendered nothing" indistinguishable from "I measured the wrong half".
 */
export type SuitePanelColumn = 'context' | { experimentName: string };

const describeColumn = (column: SuitePanelColumn): string =>
  column === 'context' ? 'Item context' : `experiment "${column.experimentName}"`;

/**
 * The evaluation-suite item sidebar on the compare route's Items tab.
 *
 * A different panel from the one `CompareExperimentsPage` models, on the same
 * URL: `ExperimentItemsTab` mounts `TestSuiteExperimentPanel` when the first
 * experiment's `evaluation_method` is `evaluation_suite` and
 * `CompareExperimentsPanel` otherwise, and only one of the two is ever given a
 * row id. They are modelled separately because they are separate components
 * with separate props — notably where each gets the project id it looks
 * attachments up under — and sharing a POM between them would hide exactly that
 * difference.
 *
 * Its root is `data-testid="eval-suite-experiment"`, which `ResizableSidePanel`
 * stamps from its `panelId`.
 */
export class SuiteExperimentPanelPage {
  constructor(
    private readonly page: Page,
    private readonly projectId: string,
    private readonly datasetId: string,
    private readonly experimentIds: string[],
  ) {}

  /** Open the Items tab with one row's sidebar already expanded. */
  async gotoItemRow(datasetItemId: string): Promise<void> {
    await test.step(`open the suite item sidebar for ${datasetItemId}`, async () => {
      const env = loadEnvConfig();
      const experiments = encodeURIComponent(JSON.stringify(this.experimentIds));
      await this.page.goto(
        `${env.baseUrl}/${env.workspace}/projects/${this.projectId}/experiments/` +
          `${this.datasetId}/compare?experiments=${experiments}&tab=items&row=${datasetItemId}`,
      );
      await expect(this.root, 'the evaluation-suite item sidebar').toBeVisible();
    });
  }

  /** The sidebar root. */
  get root(): Locator {
    return this.page.getByTestId('eval-suite-experiment');
  }

  /**
   * The sidebar's link out to the open row's suite item — the "View evaluation
   * item" tag (OPIK-8600).
   *
   * The second of the two call sites that carry the originating compare view in
   * `from`; the dataset-method one is `CompareExperimentsPage.datasetItemTag`.
   * Separate locators for the two because they are separate components
   * rendering different labels at different routes, and the Items tab mounts
   * exactly one of them on `evaluation_method` — so one can break while the
   * other keeps working, which is the same argument this POM exists for.
   *
   * A plain `Link` here, not a `NavigationTag`: it raises no tooltip, so there
   * is deliberately no tooltip reader beside this.
   */
  get evaluationItemTag(): Locator {
    return this.page.getByRole('link', { name: 'View evaluation item' });
  }

  /**
   * The evaluation-item tag's `href`, once it has rendered.
   *
   * The `toHaveCount(1)` is load-bearing, not decoration: the tag renders a
   * beat after the sidebar root becomes visible, so a read taken as soon as
   * `gotoItemRow` returns finds nothing and would report an absent link on a
   * good build. Generous timeout because the sidebar's own reads have to land
   * first.
   */
  async readEvaluationItemTagHref(): Promise<string> {
    return test.step('read the evaluation-item tag href from the sidebar', async () => {
      await expect(
        this.evaluationItemTag,
        'exactly one evaluation-item tag in the suite sidebar',
      ).toHaveCount(1, { timeout: 60_000 });
      const href = await this.evaluationItemTag.getAttribute('href');
      // Asserted, not defaulted — an href-less tag navigates nowhere while
      // looking entirely correct.
      expect(href, 'the evaluation-item tag carries an href').not.toBeNull();
      return href as string;
    });
  }

  /** Follow the evaluation-item tag and settle on the suite items page. */
  async clickEvaluationItemTag(): Promise<void> {
    await test.step('click the evaluation-item tag', async () => {
      await expect(
        this.evaluationItemTag,
        'exactly one evaluation-item tag in the suite sidebar',
      ).toHaveCount(1, { timeout: 60_000 });
      await this.evaluationItemTag.click();
      await this.page.waitForURL((url) => url.pathname.endsWith('/items'), { timeout: 30_000 });
    });
  }

  /**
   * The run tabs, in the order the panel renders them.
   *
   * `MultiRunTabs` labels them "Run 1", "Run 2", … and renders no tab list at
   * all for a single-run item, so an empty match here is a meaningful answer
   * rather than a missing selector. Anchored: `Run 1` as a substring would also
   * match a hypothetical `Run 10`.
   */
  get runTabs(): Locator {
    return this.root.getByRole('button', { name: /^Run \d+$/ });
  }

  /**
   * Show run `index` (0-based) and wait for the body to be the one that belongs
   * to it.
   *
   * The wait is on the run's own content, not on the click: `MultiRunTabs`
   * swaps the body in place, so a read taken straight after the click can still
   * see the previous run — which is precisely the cross-run bleed this panel is
   * being tested for, and would make the bug indistinguishable from a race.
   */
  async selectRun(index: number, previousText?: string): Promise<void> {
    await test.step(`show Run ${index + 1}`, async () => {
      const tab = this.runTabs.nth(index);
      await expect(tab, `the Run ${index + 1} tab`).toBeVisible();

      // Retried as a unit, and NOT because clicking is unreliable.
      // `ExperimentItemContent` holds the selected run in its own state and
      // resets it with `useEffect(() => setActiveRunIndex(0), [experimentItems])`,
      // so a refetch settling after the click bounces the panel back to Run 1 —
      // the body reverts to the first run's and stays there. Against a local
      // build that window is too small to hit; against a cloud deployment it is
      // not, and it showed up as this spec failing on staging with Run 2 still
      // rendering Run 1's output. Re-clicking is the honest response: the panel
      // really is on the wrong run, and absorbing it here keeps the assertion
      // below about CROSS-RUN BLEED rather than about query timing.
      await expect(async () => {
        await tab.click();
        // The panel's own state marker. A class is the house's last resort and
        // it is used here because `MultiRunTabs` gives its buttons no
        // aria-selected, no data-state and no test id — and the frontend is not
        // this branch's to change. React commits the highlight and the body in
        // one render, so the clicked tab carrying it is a sound settle for the
        // body being that run's.
        await expect(
          tab,
          `the Run ${index + 1} tab must be the active one after being clicked`,
        ).toHaveClass(/separator-light/, { timeout: 5_000 });
        await expect(this.outputLine, `Run ${index + 1}'s output line`).toHaveCount(1, {
          timeout: 5_000,
        });
        if (previousText !== undefined) {
          // Settle on the body having actually CHANGED, rather than on any
          // particular run's content. Waiting for the expected marker would
          // presuppose the tab order, which is the backend's to choose; waiting
          // for nothing at all would race the swap and report the previous run's
          // content as a cross-run bleed. "Switching tabs changes the body" is a
          // property the panel owes regardless of ordering, so it is the right
          // thing to wait on — and if it never changes, the message below says
          // precisely that rather than timing out on a mystery locator.
          await expect(
            this.outputLine,
            `Run ${index + 1}'s body must differ from the previously shown run's ` +
              `(${JSON.stringify(previousText)}); an unchanged body means the tab switch ` +
              'did not re-render, or this run is showing the other run\'s output',
          ).not.toHaveText(previousText, { timeout: 5_000 });
        }
      }).toPass({ timeout: 45_000 });
    });
  }

  /**
   * Every rendered text block in the sidebar.
   *
   * `.comet-markdown` covers both of `MarkdownHighlighter`'s branches (markdown
   * text becomes a `<p>` inside it, anything else a plain div with the same
   * class) and `.cm-line` the raw-JSON view behind the Pretty toggle — this
   * panel opens in the latter. A class selector is the house's last resort, but
   * this widget carries neither a test id nor a role, and
   * `CompareExperimentsPage` addresses its copy the same way.
   *
   * Deliberately wide: the sidebar also renders an "Item context" pane holding
   * the DATASET ITEM's data, which is a text block by the same markup. Narrowing
   * happens in `outputLine`.
   */
  private get outputBlocks(): Locator {
    return this.root.locator('.comet-markdown, .cm-line');
  }

  /**
   * The active run's output line specifically.
   *
   * Filtered on the placeholder token, which is what separates the run's output
   * from the Item context pane beside it: the dataset item's data carries no
   * media and so no `[image_N]`. Without the filter this resolves to both and
   * every read is a strict-mode violation.
   */
  private get outputLine(): Locator {
    return this.outputBlocks.filter({ hasText: /\[image_\d+\]/ });
  }

  /** The output text of the run currently on screen. */
  async readRunOutputText(): Promise<string> {
    return test.step('read the active run\'s output text', async () => {
      await expect(this.outputLine, 'the active run\'s rendered output').toHaveCount(1);
      return ((await this.outputLine.textContent()) ?? '').trim();
    });
  }

  /** Every inline-image thumbnail the active run is showing. */
  get runMediaThumbnails(): Locator {
    return this.root.locator('img[alt^="Base64: "]');
  }

  /**
   * The `src` of the active run's single thumbnail.
   *
   * `toHaveCount(1)` first: a run showing two pictures is one of the failures
   * worth catching (the other run's media leaking in beside its own), and
   * taking `.first()` would read straight past it.
   */
  async readRunMediaSrc(): Promise<string> {
    return test.step('read the active run\'s picture', async () => {
      const thumbnail = this.runMediaThumbnails;
      await expect(thumbnail, 'thumbnails shown by the active run').toHaveCount(1);
      await thumbnail.scrollIntoViewIfNeeded();
      // Decoded, not merely present: a wrong `src` and an unreadable one both
      // leave an `<img>` behind, and the tiles are `loading="lazy"`, so one that
      // never entered the viewport reports 0 whatever its source.
      await expect
        .poll(
          async () => thumbnail.evaluate((img) => (img as HTMLImageElement).naturalWidth),
          { message: 'naturalWidth of the active run\'s thumbnail' },
        )
        .toBeGreaterThan(0);
      const src = await thumbnail.getAttribute('src');
      expect(src, 'the active run\'s thumbnail carries a src').not.toBeNull();
      return src as string;
    });
  }

  // ---------------------------------------------------------------------------
  // The conversation view, its raw toggle and its copy control (opik#9888).
  //
  // The sidebar used to render every run as raw YAML. It now reads the
  // conversation out of the SDK's `{ input, output }` wrapper and renders it as
  // bubbles, naming the output keys it does not show. Every one of these
  // readers exists because the corresponding failure is SILENT: a wrapper left
  // unwrapped renders as JSON that looks fine, a key dropped from the hint looks
  // exactly like an output that never had one, and a raw mode that leaked to the
  // next row renders as a panel that simply looks raw.
  // ---------------------------------------------------------------------------

  /**
   * Show run `index` (0-based), settling on whatever the caller passes.
   *
   * A second run selector beside {@link selectRun}, not a replacement for it:
   * that one settles on `this.outputLine`, which is filtered on an `[image_N]`
   * placeholder, so it only works for a seed whose runs carry media. This one
   * takes the settle as a callback, so a seed whose runs are plain conversations
   * can wait on its own evidence that the swap landed.
   *
   * Retried as a unit for the reason `selectRun` documents, and NOT because
   * clicking is unreliable: `SingleExperimentSection` resets the active run with
   * `useEffect(() => setActiveRunIndex(0), [experimentItems])`, so a refetch
   * settling after the click bounces the panel back to Run 1. Against a local
   * build that window is too small to hit; against a cloud deployment it is not.
   */
  async selectRunTab(index: number, settle?: () => Promise<void>): Promise<void> {
    await test.step(`show Run ${index + 1}`, async () => {
      const tab = this.runTabs.nth(index);
      await expect(tab, `the Run ${index + 1} tab`).toBeVisible();
      await expect(async () => {
        await tab.click();
        // The panel's own state marker. A class is the house's last resort and
        // it is used here because `MultiRunTabs` gives its buttons no
        // aria-selected, no data-state and no test id. React commits the
        // highlight and the body in one render, so the clicked tab carrying it
        // is a sound settle for the body being that run's.
        await expect(
          tab,
          `the Run ${index + 1} tab must be the active one after being clicked`,
        ).toHaveClass(/separator-light/, { timeout: 5_000 });
        if (settle) await settle();
      }).toPass({ timeout: 45_000 });
    });
  }

  /**
   * One column of the sidebar, resolved by the heading that names it.
   *
   * `[data-panel]` is what react-resizable-panels stamps on each
   * `ResizablePanel`, and the `h4` inside identifies which — so neither half of
   * the lookup is positional. Every caller asserts the lookup resolved to
   * exactly one element before reading from it, the way
   * `CompareExperimentsPage.panelColumn` does, so a column matched twice fails
   * loudly rather than answering for whichever came first.
   */
  private column(column: SuitePanelColumn): Locator {
    const heading =
      column === 'context'
        ? this.page.getByRole('heading', { level: 4, name: 'Item context' })
        : this.page.getByRole('heading', { level: 4, name: column.experimentName, exact: true });
    return this.root.locator('[data-panel]').filter({ has: heading });
  }

  /** Assert a column lookup resolved, then hand it back. */
  private async resolvedColumn(column: SuitePanelColumn): Promise<Locator> {
    const found = this.column(column);
    await expect(found, `exactly one ${describeColumn(column)} column`).toHaveCount(1);
    return found;
  }

  /**
   * The roles of the message bubbles one column renders, in order.
   *
   * In order, because the order is part of what the view owes: the task input
   * renders above the task result, and a set comparison cannot see a swap.
   */
  async messageRoles(column: SuitePanelColumn): Promise<string[]> {
    return test.step(`read the message roles in the ${describeColumn(column)} column`, async () => {
      const col = await this.resolvedColumn(column);
      return (await messageRoleHeadings(col).allInnerTexts()).map((t) => t.trim());
    });
  }

  /**
   * The rendered body of the one message carrying this role, in one column.
   *
   * Reached from the header through the accordion relationship rather than by
   * index: `PrettyLLMMessage.Content` is a `role="region"` sibling of its own
   * header, so this returns the text belonging to THIS role even when several
   * bubbles are on screen. A role appearing twice fails the count rather than
   * silently answering for the first one.
   */
  async messageText(column: SuitePanelColumn, role: string): Promise<string> {
    return test.step(`read the ${role} message in the ${describeColumn(column)} column`, async () => {
      // The same level-3 heading `messageRoleHeadings` enumerates, narrowed by
      // its accessible name — which is the role, since the icons beside it
      // contribute none.
      const header = (await this.resolvedColumn(column)).getByRole('heading', {
        level: 3,
        name: role,
        exact: true,
      });
      await expect(
        header,
        `exactly one ${role} message in the ${describeColumn(column)} column`,
      ).toHaveCount(1);
      const body = header.locator('xpath=following-sibling::*[@role="region"][1]');
      await expect(body, `the ${role} message's body`).toHaveCount(1);
      return ((await body.innerText()) ?? '').trim();
    });
  }

  /**
   * The raw JSON/YAML view's lines in one column.
   *
   * `ExperimentRunOutput` passes no `prettifyConfig`, so its highlighter's
   * default mode is YAML and the raw view is always CodeMirror lines rather than
   * markdown — which is what makes a count over them a sound reading of the
   * mode. Zero in the run column is what pins the old leftover-JSON block to
   * being gone; the Item context pane's own lines are what keep that zero from
   * passing for a panel that rendered nothing at all.
   */
  rawLines(column: SuitePanelColumn): Locator {
    return codeLines(this.column(column));
  }

  /** The raw view's lines in one column, trimmed and without the blanks. */
  async readRawLines(column: SuitePanelColumn): Promise<string[]> {
    return readCodeLines(await this.resolvedColumn(column), describeColumn(column));
  }

  /** The hidden-keys hint in one column, as one whole string. */
  async readHiddenKeysHint(column: SuitePanelColumn): Promise<string> {
    return readHiddenKeysHint(await this.resolvedColumn(column), describeColumn(column));
  }

  /** Assert a column raises no hidden-keys hint at all. */
  async expectNoHiddenKeysHint(column: SuitePanelColumn): Promise<void> {
    await expectNoHiddenKeysHint(await this.resolvedColumn(column), describeColumn(column));
  }

  /** The raw/messages toggle in one column. */
  private rawToggle(column: SuitePanelColumn, label: RawToggleLabel): Locator {
    return rawToggle(this.column(column), label);
  }

  /** Switch one column into the raw view and settle on it. */
  async showRawOutput(column: SuitePanelColumn): Promise<void> {
    await test.step(`show the raw output in the ${describeColumn(column)} column`, async () => {
      await this.rawToggle(column, 'Show raw output').click();
      await this.expectRawMode(column);
    });
  }

  /** Switch one column back to the conversation view and settle on it. */
  async showAsMessages(column: SuitePanelColumn): Promise<void> {
    await test.step(`show the conversation in the ${describeColumn(column)} column`, async () => {
      await this.rawToggle(column, 'Show as messages').click();
      await this.expectMessagesMode(column);
    });
  }

  /**
   * Assert one column is showing the conversation.
   *
   * Both halves, because either alone is satisfied by the wrong thing: bubbles
   * with raw lines beside them is the pre-PR rendering, and no raw lines without
   * bubbles is an empty panel. The toggle's own label is asserted too — it reads
   * "Show raw output" exactly when the raw view is NOT the one on screen, so it
   * is the component's own statement about which branch it took.
   */
  async expectMessagesMode(column: SuitePanelColumn): Promise<void> {
    await test.step(`the ${describeColumn(column)} column shows the conversation`, async () => {
      const col = await this.resolvedColumn(column);
      await expect(
        messageRoleHeadings(col).first(),
        `a message bubble in the ${describeColumn(column)} column`,
      ).toBeVisible();
      await expect(
        this.rawLines(column),
        `the ${describeColumn(column)} column must render no raw JSON lines beside its bubbles`,
      ).toHaveCount(0);
      await expect(
        this.rawToggle(column, 'Show raw output'),
        `the ${describeColumn(column)} column's toggle must offer the raw view`,
      ).toHaveCount(1);
    });
  }

  /**
   * Assert one column is showing the raw view.
   *
   * The bubble count is the load-bearing half: the raw view replaces the
   * conversation rather than appearing under it, and a build that rendered both
   * would satisfy a lines-are-present check on its own.
   */
  async expectRawMode(column: SuitePanelColumn): Promise<void> {
    await test.step(`the ${describeColumn(column)} column shows the raw output`, async () => {
      const col = await this.resolvedColumn(column);
      await expect(
        this.rawLines(column).first(),
        `the raw view in the ${describeColumn(column)} column`,
      ).toBeVisible();
      await expect(
        messageRoleHeadings(col),
        `the ${describeColumn(column)} column must render no message bubbles in the raw view`,
      ).toHaveCount(0);
      await expect(
        this.rawToggle(column, 'Show as messages'),
        `the ${describeColumn(column)} column's toggle must offer the conversation`,
      ).toHaveCount(1);
    });
  }

  /**
   * The messages view's "Copy output" control in one column.
   *
   * `CopyButton` renders no accessible name — only a `lucide-copy` icon inside a
   * tooltip trigger — so `getByRole('button', { name: 'Copy output' })` finds
   * nothing. Scoping to the run column is what separates it from the sidebar
   * header's own "Copy ID" button, which carries the same icon; the
   * `toHaveCount(1)` in {@link copyOutput} is what keeps that scoping honest.
   */
  private copyOutputButton(column: SuitePanelColumn): Locator {
    return this.column(column).locator('button:has(svg.lucide-copy)');
  }

  /** Click the messages view's copy control. */
  async copyOutput(column: SuitePanelColumn): Promise<void> {
    await test.step(`copy the output of the ${describeColumn(column)} column`, async () => {
      const button = this.copyOutputButton(column);
      // Exactly one: in the raw view the highlighter brings its own copy control
      // (which yields the WHOLE wrapper), and clicking that one by accident would
      // make this spec pass for the payload it exists to rule out.
      await expect(
        button,
        `exactly one copy control in the ${describeColumn(column)} column`,
      ).toHaveCount(1);
      await button.click();
    });
  }

  /**
   * The clipboard's text, parsed as JSON.
   *
   * `CopyButton` goes through the `clipboard-copy` package, which writes to the
   * real system clipboard, so this reads it back the same way — the permission
   * is granted by the caller's `context.grantPermissions`.
   */
  async readClipboardJson(): Promise<unknown> {
    return test.step('read the clipboard', async () => {
      const text = await this.page.evaluate(() => navigator.clipboard.readText());
      try {
        return JSON.parse(text) as unknown;
      } catch (err) {
        throw new Error(
          `SuiteExperimentPanelPage.readClipboardJson: the clipboard did not hold JSON ` +
            `(${(err as Error).message}). It held: ${JSON.stringify(text)}`,
        );
      }
    });
  }

  /**
   * The sidebar's row-navigation buttons.
   *
   * NOT `side-panel-previous`/`side-panel-next`: `TestSuiteExperimentPanel`
   * passes its own `header`, which bypasses `ResizableSidePanel`'s own
   * navigation render and uses `ResizableSidePanelArrowNavigation` instead —
   * labelled "Previous" and "Next" beside a `HotkeyDisplay`, so the accessible
   * name is "Previous J" / "Next K" and neither carries a test id.
   */
  private get previousRowButton(): Locator {
    return this.root.getByRole('button', { name: /^Previous\b/ });
  }

  private get nextRowButton(): Locator {
    return this.root.getByRole('button', { name: /^Next\b/ });
  }

  /**
   * The row the sidebar is open on, read off the URL.
   *
   * `useExperimentItemsSidebar` holds the open row in the `row` search param and
   * row navigation replaces it, so the URL is the product's own statement about
   * which row is showing — which beats inferring it from the rendered content
   * the specs are trying to assert about.
   */
  async readActiveRowId(): Promise<string> {
    const row = new URL(this.page.url()).searchParams.get('row');
    expect(row, 'the sidebar carries its open row in the `row` search param').not.toBeNull();
    return row as string;
  }

  /**
   * Step to a neighbouring row, and report which way and onto what.
   *
   * Whichever direction is available, rather than a fixed one: "Next" is
   * disabled on the row that sits last in the grid order and "Previous" on the
   * first, and which of those the open row is depends on an ordering that
   * belongs to the backend. The assertion callers make is that the row is a
   * DIFFERENT one, which either direction satisfies — so the direction is
   * returned rather than assumed, and {@link stepBackToRow} undoes exactly it.
   */
  async stepToNeighbourRow(): Promise<{ rowId: string; direction: 'next' | 'previous' }> {
    return test.step('step to a neighbouring row', async () => {
      const before = await this.readActiveRowId();
      const forwards = await this.nextRowButton.isEnabled();
      const direction = forwards ? 'next' : 'previous';
      const button = forwards ? this.nextRowButton : this.previousRowButton;
      await expect(
        button,
        "at least one of the sidebar's row-navigation buttons must be enabled — the seed puts " +
          'several rows in the grid, and a row with no neighbour either way means the grid ' +
          'rendered one row',
      ).toBeEnabled();
      await button.click();
      await this.page.waitForURL(
        (url) => {
          const row = url.searchParams.get('row');
          return row !== null && row !== '' && row !== before;
        },
        { timeout: 30_000 },
      );
      return { rowId: await this.readActiveRowId(), direction };
    });
  }

  /**
   * Undo a {@link stepToNeighbourRow}, settling on the URL naming the row again.
   *
   * Takes the direction that was stepped rather than picking an enabled button:
   * after stepping backwards off the last row, "Previous" is usually still
   * enabled too, and clicking it would step further away while looking like a
   * return.
   */
  async stepBackToRow(datasetItemId: string, stepped: 'next' | 'previous'): Promise<void> {
    await test.step(`step back to row ${datasetItemId}`, async () => {
      const button = stepped === 'next' ? this.previousRowButton : this.nextRowButton;
      await expect(button, 'the button that undoes the step just taken').toBeEnabled();
      await button.click();
      await this.page.waitForURL((url) => url.searchParams.get('row') === datasetItemId, {
        timeout: 30_000,
      });
    });
  }
}
