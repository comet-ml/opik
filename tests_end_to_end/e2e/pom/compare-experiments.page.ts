import * as fs from 'node:fs/promises';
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
 * How long an export may take to reach the browser as a download. Generous
 * because an unscoped export re-reads the whole result set untruncated, and
 * then serialises it in the tab, before the file exists at all; this budget is
 * a failure message rather than a wait.
 */
const EXPORT_TIMEOUT_MS = 60_000;

const escapeForRegExp = (literal: string): string =>
  literal.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** How long the grid may take to answer a newly-applied filter. */
const FILTER_SETTLE_TIMEOUT_MS = 30_000;

/**
 * How long the grid's own data read may take. Generous because a deep offset
 * over a large un-aggregated experiment is the slowest shape this endpoint
 * serves, and because a page load has to get through auth and the bundle first.
 */
const GRID_READ_TIMEOUT_MS = 60_000;

/**
 * How many times a cold load of the compare view may be re-attempted when the
 * app renders its own failure panel instead of the page.
 *
 * Not flake-hiding: the panel means a request the ROUTE depends on (the project
 * read) was refused, so the grid never mounts and never issues the read this POM
 * is waiting for — the symptom is a 60s timeout on a request that was never
 * going to be made. Observed on staging after a spec had just spent its own
 * budget on a few thousand rows of API reads, i.e. it is the workspace rate
 * limiter, which is a budget over time and so clears on its own. A reload is the
 * only remedy from here, and exhausting the attempts still fails the test with
 * the panel named.
 */
const PAGE_LOAD_ATTEMPTS = 3;

/**
 * One column of the compare row-detail panel: the dataset item's, or one
 * compared experiment's.
 *
 * A discriminated value rather than an index because `DataTab` renders the
 * columns as a `ResizablePanelGroup` — dataset item first, then one panel per
 * compared experiment — and position is the only thing an index could name. A
 * spec comparing two experiments would then be one off-by-one away from
 * asserting against its neighbour and never knowing.
 */
export type PanelColumn = 'dataset' | { experimentName: string };

const describeColumn = (column: PanelColumn): string =>
  column === 'dataset' ? 'dataset item' : `experiment "${column.experimentName}"`;

/**
 * The compare view lives at /experiments/{datasetId}/compare?experiments=[...]
 * and renders the SAME page in single- and multi-experiment mode. This POM
 * targets multi-experiment (comparison) mode: two experiments over one dataset.
 *
 * In comparison mode the table is one row per DATASET ITEM. Each cell is
 * vertically split into one band per experiment, ordered by the position of
 * the experiment id in the `experiments` query array — so band index 0 is the
 * first id passed to `goto`, index 1 the second, etc.
 */
export class CompareExperimentsPage {
  constructor(
    private readonly page: Page,
    private readonly projectId: string,
    private readonly datasetId: string,
    private readonly experimentIds: string[],
  ) {}

  private compareUrl(tab: 'items' | 'config' | 'scores'): string {
    const env = loadEnvConfig();
    const experiments = encodeURIComponent(JSON.stringify(this.experimentIds));
    return `${env.baseUrl}/${env.workspace}/projects/${this.projectId}/experiments/${this.datasetId}/compare?experiments=${experiments}&tab=${tab}`;
  }

  async gotoResults(): Promise<void> {
    await test.step('open the compare Results tab', async () => {
      await this.page.goto(this.compareUrl('items'));
    });
  }

  /**
   * The pass-rate badge in the header — `CompareExperimentsDetails`' own `Tag`,
   * carrying both the "<n>% pass rate" label and the icon whose colour is the
   * verdict.
   *
   * Only rendered in SINGLE-experiment mode, and only for a test-suite
   * experiment that reports a numeric `pass_rate` (`!isCompare &&
   * isTestSuiteExperiment && isNumber`) — so a caller must open the compare
   * route with exactly one id.
   *
   * It carries no `data-testid`, and the two halves it has to be addressed by
   * are the reason this is a composition rather than a text lookup. The label
   * sits in its own `<div>` and the icon is that div's SIBLING, so the Tag is
   * the only element holding both: `hasText` with an ANCHORED regex matches
   * only an element whose entire text is the label (which rules out every
   * header ancestor, each of which carries more), and `has` the icon then rules
   * out the inner label div. A testid on the Tag would be the better handle and
   * belongs in the frontend — but a release-time spec runs against a DEPLOYED
   * build, so one added here would not exist in the bundle under test.
   */
  get passRateBadge(): Locator {
    return this.page
      .locator('div')
      .filter({ has: this.page.locator('svg.lucide-circle-check') })
      .filter({ hasText: /^\d+% pass rate$/ });
  }

  /**
   * Assert the header's pass-rate badge reads exactly `label`, with a passing
   * or failing icon.
   *
   * The label and the icon together, never one alone: the defect opik#9692
   * fixed rendered "100% pass rate" beside a RED icon, so a build that got the
   * verdict right and the number wrong — or the reverse — is exactly what this
   * has to separate. `toHaveText` is an equality, so "99%" cannot be satisfied
   * by "199%", and the colour is asserted as the CSS variable the component
   * names rather than a resolved rgb triple, which is what the estate's other
   * pass-rate assertions do (see `ExperimentGroupRows.expectGroupPassRate`).
   */
  async expectPassRateBadge(expected: {
    label: string;
    icon: 'passed' | 'failed';
  }): Promise<void> {
    await test.step(`the header badge reads "${expected.label}" with a ${expected.icon} icon`, async () => {
      const badge = this.passRateBadge;
      await expect(badge, 'exactly one pass-rate badge in the header').toHaveCount(1, {
        timeout: 30_000,
      });
      await expect(badge, 'the pass-rate badge').toHaveText(expected.label, { timeout: 30_000 });
      const icon = badge.locator('svg.lucide-circle-check');
      await expect(icon, 'exactly one status icon in the badge').toHaveCount(1);
      await expect(icon, "the badge's status icon colour").toHaveClass(
        expected.icon === 'passed'
          ? /text-\[var\(--color-green\)\]/
          : /text-\[var\(--color-red\)\]/,
      );
    });
  }

  /**
   * Open the Results tab with view state already applied, and with one row's
   * detail panel expanded.
   *
   * All of it in ONE navigation, as URL state, for the same reason
   * `gotoConfiguration` takes `diff` that way: these are the params a shared
   * link carries, and a spec that needs the view to START in this state should
   * not render three intermediate views to get there. Driving the real search
   * box is what `searchItems` is for; both paths matter.
   *
   * `search` and `height` are here because they are what a round trip has to
   * carry back and the ones a user would notice losing — a return that dropped
   * the search lands on an unfiltered grid, one that dropped the height
   * silently resets the row size. They are set verbatim, so the caller decides
   * whether the search actually matches anything.
   */
  async gotoResultsView(opts: {
    search?: string;
    height?: 'small' | 'medium' | 'large';
    row?: string;
  }): Promise<void> {
    await test.step('open the compare Results tab with view state', async () => {
      const url = new URL(this.compareUrl('items'));
      if (opts.search !== undefined) url.searchParams.set('search', opts.search);
      if (opts.height !== undefined) url.searchParams.set('height', opts.height);
      if (opts.row !== undefined) url.searchParams.set('row', opts.row);
      await this.page.goto(url.toString());
      if (opts.row !== undefined) {
        // The panel's Close control only exists once the slide-over is mounted —
        // same settle `openRowPanel` uses.
        await this.page.getByRole('button', { name: 'Close' }).waitFor({ state: 'visible' });
      }
    });
  }

  /**
   * Open the Configuration tab, optionally with "Show differences only" already
   * on.
   *
   * `diff` is URL state (`?diff=1`, a `BooleanParam`), the same the toggle
   * writes — so a spec that needs the view to START filtered gets there without
   * a render of the unfiltered table first. Driving the real switch is what
   * `setShowDifferencesOnly` is for; both paths matter, because the toggle is
   * the user's and the param is what a shared link carries.
   */
  async gotoConfiguration(opts: { diff?: boolean } = {}): Promise<void> {
    await test.step(
      `open the compare Configuration tab${opts.diff ? ' with differences only' : ''}`,
      async () => {
        const url = new URL(this.compareUrl('config'));
        if (opts.diff !== undefined) url.searchParams.set('diff', opts.diff ? '1' : '0');
        await this.page.goto(url.toString());
      },
    );
  }

  async gotoFeedbackScores(): Promise<void> {
    await test.step('open the compare Feedback scores tab', async () => {
      await this.page.goto(this.compareUrl('scores'));
    });
  }

  /**
   * Open the Results tab at an explicit page and page size, and return the read
   * the grid itself made for it.
   *
   * Both params are explicit because neither default is the suite's to assume:
   * `size` falls back to `ServiceTogglesConfig.defaultPageSize`, a per-deployment
   * value, so a spec that omitted it would be asserting different pagination
   * arithmetic on different environments. Both are URL state (`?page=`, `?size=`),
   * which is why this can be driven by navigation — the same reason
   * `sortByColumn` does.
   *
   * The grid's own response rather than the DOM, because the table is
   * virtualised: only the rows in the viewport carry a `data-row-id`, so reading
   * the rendered rows would compare a screenful against a page. The response is
   * what the page actually received, and comparing it to a direct API read at the
   * same offset is what catches the front end and the backend disagreeing about
   * which slice a page is.
   *
   * ONLY SAFE FOR PAGE 1 on a cold load. `DataTablePagination` sends the view
   * back to page 1 whenever `(page - 1) * size > total`, and `total` is still 0
   * until the row read answers — so a deep offset asked for here is requested
   * and then abandoned, leaving the footer reading 1-100. Use
   * `clickLastResultsPage` to reach the end.
   */
  async gotoResultsPage(pageNumber: number, size: number): Promise<{ total: number; ids: string[] }> {
    return test.step(`open the compare Results tab at page ${pageNumber} (size ${size})`, async () => {
      const url = new URL(this.compareUrl('items'));
      url.searchParams.set('page', String(pageNumber));
      url.searchParams.set('size', String(size));

      for (let attempt = 1; ; attempt++) {
        // The response wait has to be armed BEFORE the navigation, or the answer
        // can arrive first and the wait then hangs for a request that has already
        // been served.
        const settled = this.gridReadFor(pageNumber, size);
        // The loser of the race below is abandoned; without this its rejection
        // lands as an unhandled promise and Playwright reports it against
        // whichever step happens to be open at the time.
        settled.catch(() => {});

        await this.page.goto(url.toString());

        // Armed only AFTER the navigation, and that ordering is load-bearing on
        // a retry: the previous attempt's failure panel is still in the DOM until
        // the new document replaces it, so a wait armed before `goto` would see
        // the OLD panel, resolve immediately, and spend every remaining attempt
        // in a few milliseconds without ever giving the reload a chance.
        // Registering here is safe for the fast case too — a panel already
        // rendered by the time `goto` resolves satisfies `visible` at once.
        const failed = this.appFailurePanel.waitFor({
          state: 'visible',
          timeout: GRID_READ_TIMEOUT_MS,
        });
        failed.catch(() => {});

        const outcome = await Promise.race([
          settled.then((response) => ({ kind: 'read' as const, response })),
          failed.then(() => ({ kind: 'failed' as const })),
        ]);

        if (outcome.kind === 'read') return this.readGridAnswer(outcome.response, pageNumber);

        if (attempt >= PAGE_LOAD_ATTEMPTS) {
          throw new Error(
            `CompareExperimentsPage.gotoResultsPage: the app rendered "Something went wrong" ` +
              `instead of the compare view on all ${attempt} attempts, so the grid never issued ` +
              `its read of page ${pageNumber}. A request the route depends on is being refused — ` +
              'check the workspace rate limiter before reading this as a paging defect.',
          );
        }
      }
    });
  }

  /** The grid's own data read for one exact offset. */
  private gridReadFor(pageNumber: number, size: number) {
    // Matched on parsed params, never a substring: `page=1` occurs inside
    // `page=10`, and the whole point of this helper is which offset was read.
    return this.page.waitForResponse((response) => {
      const requested = new URL(response.url());
      return (
        requested.pathname.endsWith('/items/experiments/items') &&
        requested.searchParams.get('page') === String(pageNumber) &&
        requested.searchParams.get('size') === String(size) &&
        response.ok()
      );
    }, { timeout: GRID_READ_TIMEOUT_MS });
  }

  /**
   * The app's route-level failure card — what renders in place of the page when
   * a read the route depends on is refused.
   *
   * Matched on the heading text because the card carries no `data-testid`; it is
   * only ever used to decide "the page is not coming", never asserted on, so a
   * text match is proportionate here.
   */
  private get appFailurePanel(): Locator {
    return this.page.getByRole('heading', { level: 3, name: 'Something went wrong' });
  }

  /**
   * The grid's own data response, narrowed to the two fields a paging assertion
   * reads.
   *
   * `total` and `content` are both checked rather than defaulted: a page that
   * answered without them is indistinguishable from an empty comparison once a
   * `?? 0` or a `?? []` has been applied, and "the grid received no rows" is
   * exactly the failure these callers exist to catch.
   */
  private async readGridAnswer(
    response: import('@playwright/test').Response,
    pageNumber: number,
  ): Promise<{ total: number; ids: string[] }> {
    const body: unknown = await response.json();
    const { total, content } = body as { total?: unknown; content?: unknown };
    if (typeof total !== 'number') {
      throw new Error(
        `CompareExperimentsPage: the grid's read of page ${pageNumber} answered without a total — ` +
          'cannot tell a complete comparison from a partial one.',
      );
    }
    if (!Array.isArray(content)) {
      throw new Error(
        `CompareExperimentsPage: the grid's read of page ${pageNumber} answered with no content ` +
          `array (got ${typeof content}).`,
      );
    }
    return { total, ids: content.map((row) => String((row as { id: unknown }).id)) };
  }

  /**
   * Click through to the last page, and return the read the grid made for it.
   *
   * By the control rather than by `?page=`, and NOT as a matter of taste.
   * `DataTablePagination` runs `if (page !== 1 && (page - 1) * size > total)
   * pageChange(1)` in an effect that sits above its own `total === 0` early
   * return, so on a cold document load at a deep offset the row read has not
   * answered yet, `total` is still 0, and the component sends the view back to
   * page 1 before the data arrives. The request for the deep page IS issued, so a
   * spec that waited on the response and then read the footer would be told 1-100
   * while believing it had jumped to the end. Clicking gets there with `total`
   * already known, which is also the only way a user reaches it.
   *
   * `expectedPage` is passed in rather than read off the control so the wait
   * pins the offset the caller means; a mismatch fails on the response wait
   * instead of silently asserting against whatever page was served.
   */
  async clickLastResultsPage(
    expectedPage: number,
    size: number,
  ): Promise<{ total: number; ids: string[] }> {
    return test.step(`jump to the last page (${expectedPage})`, async () => {
      const button = this.lastPageButton;
      await expect(button, 'exactly one last-page control').toHaveCount(1);
      await expect(button, 'last-page control').toBeEnabled();

      const settled = this.gridReadFor(expectedPage, size);
      await button.click();
      return this.readGridAnswer(await settled, expectedPage);
    });
  }

  /**
   * Assert the pagination footer reads exactly this.
   *
   * The footer is the only place the grid states its own paging arithmetic — the
   * offset it believes it is at and the total it believes exists — so at a deep
   * offset it is the user-visible half of "the pages partition the experiment".
   * Note the asymmetric formatting the component produces: the from-to pair is
   * raw (`4901-5000`) while the total is localised (`5,000`).
   *
   * Addressed by its text. `DataTablePagination` is shared across every table in
   * the app and carries no `data-testid`, and the footer is a bare `<span>` with
   * no role or label, so there is nothing more stable to select on. A
   * `data-testid` belongs on that component — it is not added here for the reason
   * `exportButton` below gives: these specs run against a pre-built deployment,
   * where a front-end attribute added alongside them would not exist. The count
   * assertion keeps the match honest — the sibling "Rows per page:" span has the
   * same class, and a second paginator on the page would be a real ambiguity
   * rather than something to silently take the first of.
   */
  async expectPaginationFooter(expected: string): Promise<void> {
    await test.step(`the pagination footer reads "${expected}"`, async () => {
      const footer = this.paginationFooter;
      await expect(footer, 'exactly one pagination footer').toHaveCount(1);
      await expect(footer, 'pagination footer').toHaveText(expected);
    });
  }

  private get paginationFooter(): Locator {
    return this.page.locator('span.comet-body-s').filter({ hasText: /^Showing / });
  }

  /**
   * The "jump to last page" control — icon-only, no accessible name and no
   * `data-testid`, so it is addressed by its Lucide icon class, the same idiom
   * `exportButton` and `filtersButton` below already use for this shared
   * component. Callers assert `toHaveCount(1)` before clicking.
   */
  private get lastPageButton(): Locator {
    return this.page.locator('button:has(svg.lucide-chevron-last)');
  }

  async waitForResultsReady(): Promise<void> {
    await test.step('wait for the Results grid to render', async () => {
      await this.compareHeading.waitFor({ state: 'visible' });
      await this.itemRows.first().waitFor({ state: 'visible' });
    });
  }

  async countItemRows(): Promise<number> {
    return this.itemRows.count();
  }

  async expectCompareModeHeader(experimentCount: number): Promise<void> {
    await test.step(`header reads "Compare (${experimentCount})"`, async () => {
      await expect(this.compareHeading).toHaveText(`Compare (${experimentCount})`);
    });
  }

  async expectExperimentNamesInSummary(names: string[]): Promise<void> {
    await test.step('both experiment names appear in the compare summary', async () => {
      const summary = this.compareSummary;
      await expect(summary, 'compare summary row').toBeVisible();
      for (const name of names) {
        await expect(
          summary.getByText(name, { exact: true }),
          `experiment "${name}" named in the compare summary`,
        ).toBeVisible();
      }
    });
  }

  /**
   * The per-experiment score for one shared dataset item. `experimentIndex` is
   * the position of the experiment in the array passed to the constructor,
   * which is the order the split bands render in.
   */
  async readItemScore(datasetItemId: string, experimentIndex: number, metricName: string): Promise<number> {
    return test.step(`read score for item ${datasetItemId} / experiment #${experimentIndex}`, async () => {
      const band = this.splitBand(datasetItemId, experimentIndex, `feedback_scores_${metricName}`);
      await expect(band, `score band for item ${datasetItemId} experiment #${experimentIndex}`).toBeVisible();
      const text = ((await band.textContent()) ?? '').trim();
      const value = parseFloat(text);
      if (Number.isNaN(value)) {
        throw new Error(
          `CompareExperimentsPage.readItemScore: could not parse "${text}" for item ${datasetItemId} experiment #${experimentIndex}`,
        );
      }
      return value;
    });
  }

  /** The per-experiment evaluation-task output for one shared dataset item. */
  async readItemOutput(datasetItemId: string, experimentIndex: number): Promise<string> {
    return test.step(`read output for item ${datasetItemId} / experiment #${experimentIndex}`, async () => {
      const band = this.splitBand(datasetItemId, experimentIndex, 'output_output');
      await expect(band, `output band for item ${datasetItemId} experiment #${experimentIndex}`).toBeVisible();
      return ((await band.textContent()) ?? '').trim();
    });
  }

  /** The aggregate (mean) score for one experiment on the Feedback scores tab. */
  async readAggregateScore(experimentId: string): Promise<number> {
    return test.step(`read aggregate score for experiment ${experimentId}`, async () => {
      const cell = this.page.locator(`td[data-cell-id="0_${experimentId}"]`);
      await expect(cell, `aggregate score cell for experiment ${experimentId}`).toBeVisible();
      const value = parseFloat(((await cell.textContent()) ?? '').trim());
      if (Number.isNaN(value)) {
        throw new Error(`CompareExperimentsPage.readAggregateScore: could not parse a number for ${experimentId}`);
      }
      return value;
    });
  }

  async searchItems(term: string): Promise<void> {
    await test.step(`search the grid for "${term}"`, async () => {
      const url = new URL(this.page.url());
      url.searchParams.set('search', term);
      await this.page.goto(url.toString());
      // Wait for the grid to settle on the filtered result: either matching
      // rows, or the explicit no-data row — not the mid-reload empty table.
      await this.page
        .locator('tbody tr[data-row-id], tbody tr[data-testid="no-data-row"]')
        .first()
        .waitFor({ state: 'visible' });
    });
  }

  async openRowPanel(datasetItemId: string): Promise<void> {
    await test.step(`open the detail panel for item ${datasetItemId}`, async () => {
      const url = new URL(this.page.url());
      url.searchParams.set('row', datasetItemId);
      await this.page.goto(url.toString());
      // The panel's Close control only exists once the slide-over is mounted.
      await this.page.getByRole('button', { name: 'Close' }).waitFor({ state: 'visible' });
    });
  }

  /**
   * In the row-detail panel each compared experiment is its own section headed
   * by an h2 with the experiment name; assert both the output and score there.
   */
  async expectPanelExperimentResult(
    experimentName: string,
    expected: { output: string; score: number; metricName: string },
  ): Promise<void> {
    await test.step(`panel shows ${experimentName}'s output and score`, async () => {
      const section = this.panelExperimentSection(experimentName);
      await expect(section, `panel section for ${experimentName}`).toBeVisible();
      await expect(section, `${experimentName} output in panel`).toContainText(expected.output);
      const scoreRow = section.locator('tr', { hasText: expected.metricName });
      await expect(scoreRow, `${experimentName} ${expected.metricName} score row`)
        .toContainText(String(expected.score));
    });
  }

  /**
   * The output text as the row-detail panel renders it, with every inline image
   * already replaced by its `[image_N]` placeholder.
   *
   * Read off the panel rather than the grid cell behind it: the grid shows a
   * truncated projection, and the placeholder numbering is only meaningful next
   * to the thumbnails, which render in the panel alone.
   */
  async readPanelOutputText(): Promise<string> {
    return test.step('read the output text in the row-detail panel', async () => {
      const output = this.panelOutputBlock;
      // Count first: every thumbnail is also labelled with its placeholder, so a
      // locator that widened to pick one of those up would return
      // "Base64: [image_0]" and compare it happily against the output line.
      await expect(output, 'the rendered output carrying image placeholders').toHaveCount(1);
      await output.scrollIntoViewIfNeeded();
      return ((await output.textContent()) ?? '').trim();
    });
  }

  /**
   * The rendered output line, in either of the two ways the panel can show it.
   *
   * `p` is the prettified view (the default, a markdown paragraph); `.cm-line`
   * is the raw JSON view behind the same toggle. Matching both keeps the spec
   * independent of which one a session happens to open in, and either way the
   * element type is what excludes the thumbnail labels — those are spans, and
   * they carry the very same `[image_N]` tokens.
   */
  private get panelOutputBlock(): Locator {
    return this.rowPanel.locator('p, .cm-line').filter({ hasText: /\[image_\d+\]/ });
  }

  /**
   * One inline-image thumbnail in the row-detail panel, addressed by the
   * placeholder token it is labelled with.
   *
   * By placeholder, never by position. `AttachmentsList` re-sorts by media type
   * and deduplicates by URL before rendering, so display order tracks neither
   * the order the images appeared in the output nor the order they were
   * numbered in — an index-based locator would be asserting on that sort. The
   * alt text is the only thing tying a rendered picture back to the token in the
   * text, which is exactly the mapping OPIK-4954 fixed.
   */
  panelMediaThumbnail(placeholder: string): Locator {
    return this.rowPanel.locator(`img[alt="Base64: ${placeholder}"]`);
  }

  /** Every inline-image thumbnail in the row-detail panel. */
  get panelMediaThumbnails(): Locator {
    return this.rowPanel.locator('img[alt^="Base64: "]');
  }

  /**
   * Assert one thumbnail resolves to one exact picture.
   *
   * `toHaveCount(1)` before reading the `src`, so an ambiguous match fails loudly
   * instead of silently asserting against whichever element came first.
   */
  async expectThumbnailResolvesTo(placeholder: string, expectedUrl: string): Promise<void> {
    await test.step(`${placeholder} resolves to its own picture`, async () => {
      const thumbnail = this.panelMediaThumbnail(placeholder);
      await expect(thumbnail, `exactly one thumbnail labelled ${placeholder}`).toHaveCount(1);
      await expect(thumbnail, `the picture ${placeholder} resolves to`).toHaveAttribute(
        'src',
        expectedUrl,
      );
    });
  }

  /**
   * The thumbnail actually decoded, rather than rendering as a broken image.
   *
   * A wrong `src` and an unreadable one both leave an `<img>` in the DOM, so the
   * attribute assertion alone cannot tell "resolved to the right picture" from
   * "resolved to a 404".
   */
  async expectThumbnailDecodes(placeholder: string): Promise<void> {
    await test.step(`${placeholder} decodes`, async () => {
      const thumbnail = this.panelMediaThumbnail(placeholder);
      await expect(thumbnail, `${placeholder} is visible`).toBeVisible();
      // Scrolled into view first: the thumbnails are `loading="lazy"`, so one
      // that has never entered the viewport reports naturalWidth 0 whether its
      // source is good or not.
      await thumbnail.scrollIntoViewIfNeeded();
      await expect
        .poll(
          async () => thumbnail.evaluate((img) => (img as HTMLImageElement).naturalWidth),
          { message: `naturalWidth of the ${placeholder} thumbnail` },
        )
        .toBeGreaterThan(0);
    });
  }

  /**
   * One UPLOADED-attachment thumbnail in the row-detail panel, addressed by the
   * file name it is labelled with.
   *
   * A separate locator from `panelMediaThumbnail` because the two sources label
   * their tiles differently, and deliberately so: `useExperimentItemMedia` names
   * an inline image for the placeholder it was lifted out of ("Base64: [image_0]")
   * and an attachment for its `file_name`. Matching the file name exactly is what
   * keeps this from also selecting an inline tile.
   */
  panelAttachmentThumbnail(fileName: string): Locator {
    return this.rowPanel.locator(`img[alt="${fileName}"]`);
  }

  /**
   * Assert one uploaded attachment is on screen as a picture that actually
   * decoded.
   *
   * `toHaveCount(1)` before anything else, so an ambiguous match fails loudly
   * rather than silently asserting against whichever tile came first; and
   * `naturalWidth` after, because a tile whose `src` 404s is still an `<img>`
   * that `toBeVisible()` accepts. The thumbnails are `loading="lazy"`, so one
   * that has never entered the viewport reports 0 whatever its source.
   */
  async expectAttachmentThumbnailDecodes(fileName: string): Promise<void> {
    await test.step(`the attachment ${fileName} renders as a decoded picture`, async () => {
      const thumbnail = this.panelAttachmentThumbnail(fileName);
      await expect(thumbnail, `exactly one thumbnail labelled ${fileName}`).toHaveCount(1);
      await expect(thumbnail, `${fileName} is visible`).toBeVisible();
      await thumbnail.scrollIntoViewIfNeeded();
      await expect
        .poll(
          async () => thumbnail.evaluate((img) => (img as HTMLImageElement).naturalWidth),
          { message: `naturalWidth of the ${fileName} thumbnail` },
        )
        .toBeGreaterThan(0);
    });
  }

  /**
   * The row-detail panel's "Attachments" collapsible section header.
   *
   * `AttachmentsList` renders `null` when it resolved no media at all, so this
   * is absent — not merely empty — for an item with nothing to show. Addressed
   * the same way `TracePanelPage` addresses its own copy of this section.
   */
  get panelAttachmentsSection(): Locator {
    return this.rowPanel.getByRole('button', { name: 'Attachments' });
  }

  /** Every media tile in the row-detail panel, whatever its source. */
  get panelAllThumbnails(): Locator {
    return this.rowPanel.locator('img[alt]');
  }

  /**
   * The output text in the row-detail panel for an item carrying NO
   * `[image_N]` placeholders.
   *
   * A separate reader from `readPanelOutputText`, which filters on `[image_N]`
   * — precisely what a media-free output does not have, so it would match
   * nothing here.
   *
   * `.comet-markdown` rather than `p`, because `MarkdownHighlighter` picks its
   * element from the content: `isStringMarkdown` text goes through
   * `ReactMarkdown` and comes out as a `<p>`, while anything else lands in a
   * plain `<div class="comet-markdown whitespace-pre-wrap">`. Prose that happens
   * to contain no markdown takes the second branch, so matching on `p` alone
   * finds nothing. Both branches carry `comet-markdown`, which makes it the one
   * handle that spans them; `.cm-line` covers the raw-JSON view behind the
   * Pretty toggle. A class selector is the last resort in the house order, but
   * this widget exposes neither a test id nor a role, and the sibling reader
   * above already addresses it the same way.
   */
  async readPanelOutputTextContaining(needle: string): Promise<string> {
    return test.step(`read the output line containing ${JSON.stringify(needle)}`, async () => {
      const output = this.rowPanel.locator('.comet-markdown, .cm-line').filter({ hasText: needle });
      await expect(output, `the rendered output line carrying ${JSON.stringify(needle)}`)
        .toHaveCount(1);
      await output.scrollIntoViewIfNeeded();
      return ((await output.textContent()) ?? '').trim();
    });
  }

  /** The compare row-detail slide-over. */
  private get rowPanel(): Locator {
    return this.page.getByTestId('compare-experiments');
  }

  /**
   * The row-detail panel's link out to the open row's dataset item — the
   * "View in dataset" tag in the dataset-item column (OPIK-8600).
   *
   * Addressed by role and accessible name, which `ResourceLink` supplies from
   * the tag's own text. Page-scoped rather than reached through `rowPanel`
   * because the tag is the only one of its name on the view and the panel is a
   * portal-adjacent slide-over; every caller asserts the lookup resolved to
   * exactly one element, so an ambiguous match fails rather than guessing.
   */
  get datasetItemTag(): Locator {
    return this.page.getByRole('link', { name: 'View in dataset' });
  }

  /**
   * The dataset-item tag's `href`, once it has rendered.
   *
   * The wait is a `toHaveCount(1)` rather than a bare read: the Data tab mounts
   * a beat after the panel's Close control appears, so a read taken as soon as
   * the panel is open finds nothing and would report an absent link on a
   * perfectly good build.
   */
  async readDatasetItemTagHref(): Promise<string> {
    return test.step('read the dataset-item tag href from the row panel', async () => {
      await expect(this.datasetItemTag, 'exactly one dataset-item tag in the row panel').toHaveCount(
        1,
        { timeout: GRID_READ_TIMEOUT_MS },
      );
      const href = await this.datasetItemTag.getAttribute('href');
      // Asserted, not defaulted: a tag rendered without an href looks identical
      // and navigates nowhere, which is a defect rather than an empty string.
      expect(href, 'the dataset-item tag carries an href').not.toBeNull();
      return href as string;
    });
  }

  /** Follow the dataset-item tag and settle on the dataset items page. */
  async clickDatasetItemTag(): Promise<void> {
    await test.step('click the dataset-item tag', async () => {
      await expect(this.datasetItemTag, 'exactly one dataset-item tag in the row panel').toHaveCount(
        1,
        { timeout: GRID_READ_TIMEOUT_MS },
      );
      await this.datasetItemTag.click();
      await this.page.waitForURL((url) => url.pathname.endsWith('/items'), { timeout: 30_000 });
    });
  }

  /**
   * One column of the row-detail panel, resolved by what it is HEADED with.
   *
   * The dataset item's column is the one headed "Dataset item"; an
   * experiment's is the one headed by its own name (the `h2` the viewer
   * renders). `[data-panel]` is the wrapper react-resizable-panels stamps on
   * each, so the heading identifies the column and the attribute bounds it —
   * neither half is positional. Every caller below asserts its own lookup
   * resolved to exactly one element before reading from it, so a column that
   * matched twice fails loudly rather than answering for the first one.
   */
  private panelColumn(column: PanelColumn): Locator {
    const heading =
      column === 'dataset'
        ? this.page.getByRole('heading', { level: 4, name: 'Dataset item' })
        : this.page.getByRole('heading', { level: 2, name: column.experimentName });
    return this.rowPanel.locator('[data-panel]').filter({ has: heading });
  }

  /**
   * The roles of the message bubbles one column renders, in order.
   *
   * `PrettyLLMMessageHeader` is an accordion trigger, which Radix wraps in an
   * `h3` — so a bubble's role is readable as a heading rather than through the
   * icon or the styling that carries it visually. The panel's other sections
   * (Attachments, Feedback scores, Comments) are buttons, not headings, so a
   * level-3 heading inside a column is a message and nothing else.
   *
   * In order, because the order IS part of what the view has to get right: a
   * conversation whose System bubble rendered after its User one is a different
   * conversation, and a set comparison cannot see it.
   */
  async panelMessageRoles(column: PanelColumn): Promise<string[]> {
    return test.step(`read the message roles in the ${describeColumn(column)} column`, async () => {
      const col = this.panelColumn(column);
      await expect(col, `exactly one ${describeColumn(column)} column`).toHaveCount(1);
      return (await messageRoleHeadings(col).allInnerTexts()).map((t) => t.trim());
    });
  }

  /**
   * The rendered body of the one message carrying this role, in one column.
   *
   * The body is reached from the header through the accordion relationship
   * rather than by index: `PrettyLLMMessage.Content` is a `role="region"`
   * sibling of the header inside the same item, so this returns the text
   * belonging to THIS role even when the column renders several bubbles. A role
   * appearing twice fails the count rather than silently taking the first.
   */
  async panelMessageText(column: PanelColumn, role: string): Promise<string> {
    return test.step(`read the ${role} message in the ${describeColumn(column)} column`, async () => {
      const header = this.panelColumn(column).getByRole('heading', {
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
   * The lines of the leftover-keys block in one column — the keys the
   * conversation view does not itself render, which the panel shows beneath it.
   *
   * Lines rather than one string, so a caller can compare the WHOLE block and
   * catch a key that was dropped as well as one that leaked in.
   *
   * Read off CodeMirror's own line elements, which means this only sees the
   * block in its YAML/JSON mode. That is the mode a leftover block of two or
   * more keys renders in — `generateSyntaxHighlighterCode` falls back to YAML
   * whenever the payload cannot be prettified — but a SINGLE leftover key can
   * be prettified, and then the block renders as markdown with no lines at all
   * (and, today, without naming the key). Seed at least two.
   *
   * Since opik#9888 this block exists in the DATASET-ITEM column only. The
   * experiment column's equivalent was removed: the output keys the conversation
   * does not render are named in a hint instead, which is
   * {@link panelHiddenKeysHint}. Calling this for an experiment column waits for
   * a block that is not coming and fails as a timeout — use
   * {@link panelCodeLines} to assert its absence.
   */
  async panelRemainingKeyLines(column: PanelColumn): Promise<string[]> {
    const col = this.panelColumn(column);
    await expect(col, `exactly one ${describeColumn(column)} column`).toHaveCount(1);
    return readCodeLines(col, describeColumn(column));
  }

  /**
   * The code lines one column renders, as a locator, for asserting a COUNT.
   *
   * The half `panelRemainingKeyLines` cannot express: since opik#9888 the
   * EXPERIMENT column renders no leftover block at all — the keys the
   * conversation leaves out are named in a hint instead — and "there is no
   * block" is a claim about zero lines, which a reader that first waits for one
   * to be visible can only make by timing out.
   */
  panelCodeLines(column: PanelColumn): Locator {
    return codeLines(this.panelColumn(column));
  }

  /**
   * The hidden-keys hint under one column's conversation, as one whole string.
   *
   * What replaced the leftover-JSON block in opik#9888: the keys the messages
   * view does not render are now named rather than rendered. Read as one string
   * so a caller can assert the WHOLE sentence — a key dropped and a key leaked
   * in both have to fail, which is the property the removed block's line-by-line
   * assertion used to protect.
   */
  async panelHiddenKeysHint(column: PanelColumn): Promise<string> {
    const col = this.panelColumn(column);
    await expect(col, `exactly one ${describeColumn(column)} column`).toHaveCount(1);
    return readHiddenKeysHint(col, describeColumn(column));
  }

  /** Assert one column of the row panel raises no hidden-keys hint at all. */
  async expectPanelNoHiddenKeysHint(column: PanelColumn): Promise<void> {
    const col = this.panelColumn(column);
    await expect(col, `exactly one ${describeColumn(column)} column`).toHaveCount(1);
    await expectNoHiddenKeysHint(col, describeColumn(column));
  }

  /**
   * Flip one column of the row panel into the raw view, and settle on it.
   *
   * Both halves of the settle, because either alone is satisfied by the wrong
   * thing: lines without the bubbles gone is the pre-opik#9888 rendering, and
   * bubbles gone without lines is an empty column.
   */
  async showPanelRawOutput(column: PanelColumn): Promise<void> {
    await test.step(`show the raw output in the ${describeColumn(column)} column`, async () => {
      const col = this.panelColumn(column);
      await expect(col, `exactly one ${describeColumn(column)} column`).toHaveCount(1);
      await this.panelRawToggle(column, 'Show raw output').click();
      await expect(
        codeLines(col).first(),
        `the raw view in the ${describeColumn(column)} column`,
      ).toBeVisible();
      await expect(
        messageRoleHeadings(col),
        `the ${describeColumn(column)} column must render no bubbles in the raw view`,
      ).toHaveCount(0);
    });
  }

  /** The raw/messages toggle in one column of the row panel. */
  private panelRawToggle(column: PanelColumn, label: RawToggleLabel): Locator {
    return rawToggle(this.panelColumn(column), label);
  }

  async expectExperimentColumnsInConfiguration(experiments: { id: string; name: string }[]): Promise<void> {
    await test.step('each experiment is a named column on the Configuration tab', async () => {
      for (const exp of experiments) {
        await expect(
          this.configHeader(exp.id),
          `configuration column header for experiment ${exp.id}`,
        ).toContainText(exp.name);
      }
    });
  }

  /**
   * Every Configuration row name, in render order.
   *
   * Order is part of the contract: the synthetic prompt-version row is
   * prepended to the metadata rows rather than sorted in among them, so
   * "it is the first row" is an assertion a spec can make and a regression
   * that reordered it would be invisible to a set comparison.
   */
  async configRowNames(): Promise<string[]> {
    return test.step('read the Configuration row names in order', async () => {
      await this.configTableSettled();
      return (await this.configNameCells.allInnerTexts()).map((t) => t.trim());
    });
  }

  /** The number of rows currently rendered on the Configuration tab. */
  async countConfigRows(): Promise<number> {
    return test.step('count the Configuration rows', async () => {
      await this.configTableSettled();
      return this.page.locator('tbody tr[data-row-id]').count();
    });
  }

  async expectConfigRowAbsent(rowName: string): Promise<void> {
    await test.step(`the "${rowName}" Configuration row is not rendered`, async () => {
      await this.configTableSettled();
      await expect(
        this.configRow(rowName),
        `Configuration row named "${rowName}"`,
      ).toHaveCount(0);
    });
  }

  /**
   * The text of one experiment's cell on one Configuration row.
   *
   * The row is found by its own name — anchored and exact, so "Prompt version
   * (linked)" cannot also match a longer row — and the cell is then addressed
   * by the EXPERIMENT ID, which is the table's column id. Neither half is
   * positional: the Configuration table's columns are resizable and the row set
   * changes with the search box and the diff toggle, so an `nth-child` lookup
   * here would silently read a different experiment.
   */
  async configCellText(rowName: string, experimentId: string): Promise<string> {
    return test.step(`read the "${rowName}" cell for experiment ${experimentId}`, async () => {
      const cell = await this.configCell(rowName, experimentId);
      return ((await cell.innerText()) ?? '').trim();
    });
  }

  /**
   * The prompt-version tags rendered in one experiment's cell.
   *
   * `ResourceLink` renders each tag as an anchor whether or not it is
   * navigable, so this is also how a DELETED prompt's tag is reached — which is
   * the point: the deleted state is an anchor that lost its `href`, not a tag
   * that disappeared. Zero of these means the cell fell back to plain text,
   * which is what "No value" and the diff view both do.
   */
  async configCellPromptTags(rowName: string, experimentId: string): Promise<Locator> {
    const cell = await this.configCell(rowName, experimentId);
    return cell.locator('a');
  }

  /**
   * Type into the Configuration tab's "Search by name" box and wait for the
   * table to answer.
   *
   * The filter is client-side over rows already loaded, so the settle point is
   * the search having been committed to the URL (`?searchConfig=`), which is
   * what the table filters from — not a network response, of which there is
   * none.
   */
  async searchConfiguration(text: string): Promise<void> {
    await test.step(`search the Configuration rows for "${text}"`, async () => {
      const search = this.page.getByPlaceholder('Search by name');
      await search.fill(text);
      await this.page.waitForURL(
        (url) => (url.searchParams.get('searchConfig') ?? '') === text,
      );
    });
  }

  /**
   * Drive the real "Show differences only" switch and wait for the table to
   * re-render under it.
   *
   * Through the control rather than the `diff` query param because the switch
   * is the interaction under test; `gotoConfiguration({ diff })` covers the
   * link-arriving-pre-filtered path separately. The settle point is the switch's
   * own `aria-checked`, which React flips in the same commit as the filtered
   * rows.
   */
  async setShowDifferencesOnly(on: boolean): Promise<void> {
    await test.step(`turn "Show differences only" ${on ? 'on' : 'off'}`, async () => {
      const toggle = this.showDifferencesOnlyToggle;
      await expect(toggle, 'the Show differences only switch').toHaveCount(1);
      if ((await toggle.getAttribute('aria-checked')) !== String(on)) {
        await toggle.click();
      }
      await expect(toggle, 'Show differences only after the click').toHaveAttribute(
        'aria-checked',
        String(on),
      );
    });
  }

  /** The "Show differences only" switch — labelled, compare mode only. */
  get showDifferencesOnlyToggle(): Locator {
    return this.page.getByRole('switch', { name: 'Show differences only' });
  }

  /**
   * The two sides of the text diff rendered in a non-baseline Configuration
   * cell while "Show differences only" is on.
   *
   * Read by the diff's own colour tokens rather than by position: `TextDiff`
   * emits one span per line-level change, and which of them is the removal is
   * carried by the class, not by the order they happen to render in. Returning
   * both sides lets a spec assert the baseline's value was struck out AND the
   * new value added, which is what distinguishes a real diff from a cell that
   * merely echoed one of the two strings.
   */
  async configCellDiffSides(
    rowName: string,
    experimentId: string,
  ): Promise<{ removed: string[]; added: string[] }> {
    return test.step(`read the diff in the "${rowName}" cell for experiment ${experimentId}`, async () => {
      const cell = await this.configCell(rowName, experimentId);
      const read = async (token: string): Promise<string[]> =>
        (await cell.locator(`[class*="${token}"]`).allInnerTexts()).map((t) => t.trim());
      return { removed: await read('bg-diff-removed-bg'), added: await read('bg-diff-added-bg') };
    });
  }

  /**
   * Every prompt tag on the page rendering `ResourceLink`'s deleted state.
   *
   * Matched on the rendered words rather than on a disabled attribute, because
   * the regression this guards turns the tag into an ENABLED link with an empty
   * label: such a tag is still an anchor, still a tag, and differs only in what
   * it says. Anchored and exact so a tooltip or a longer label cannot satisfy
   * it.
   *
   * A deleted resource's anchor keeps rendering as an `<a>`; it loses its
   * `href` and gains `aria-disabled`, so it is found exactly the way a live
   * one is.
   */
  deletedPromptTags(): Locator {
    return this.page.locator('a').filter({ hasText: /^\s*Deleted prompt\s*$/ });
  }

  /**
   * A tag that must not navigate: marked disabled, carrying no `href`, and
   * leaving the URL alone when clicked anyway.
   *
   * All three, because each covers a different way the deleted state can break.
   * `aria-disabled` is what a screen reader and Playwright's own actionability
   * check read; the absent `href` is what stops a middle-click; and the click
   * is what catches a build that kept both of those and dropped only the
   * router `<Link>`'s `disabled` prop, which would navigate while looking
   * perfectly correct in the DOM.
   *
   * The click is forced deliberately. Playwright refuses to click an
   * `aria-disabled` element, so an ordinary click here would time out on a
   * PASSING build and pass on a broken one — precisely backwards. Forcing it
   * dispatches the event in both worlds and lets the URL answer.
   */
  async expectTagNotNavigable(tag: Locator, what: string): Promise<void> {
    await test.step(`${what} does not navigate`, async () => {
      await expect(tag, `${what} is marked disabled`).toHaveAttribute(
        'aria-disabled',
        'true',
      );
      await expect(tag, `${what} href`).not.toHaveAttribute('href', /./);
      const before = this.page.url();
      await tag.click({ force: true });
      await expect
        .poll(() => this.page.url(), { message: `URL after clicking ${what}` })
        .toBe(before);
    });
  }

  /**
   * Hover a tag and read the tooltip it raises. Radix portals tooltip content
   * out of the cell, so it is looked up at page scope by role rather than
   * through the tag, and `TooltipWrapper` opens on a timer, so the wait is on
   * the tooltip appearing rather than on a fixed delay.
   */
  async tagTooltipText(tag: Locator): Promise<string> {
    return test.step('hover the tag and read its tooltip', async () => {
      await tag.hover();
      const tooltip = this.page.getByRole('tooltip');
      await expect(tooltip.first(), 'tooltip raised by the tag').toBeVisible({
        timeout: 10_000,
      });
      return ((await tooltip.first().innerText()) ?? '').trim();
    });
  }

  /**
   * One Configuration row, found by the exact text of its Name cell.
   *
   * Anchored with `^…$` rather than matched as a substring: a `hasText`
   * containment filter for "Prompt version" would also match a user metadata
   * key called "Prompt version history", and the product deliberately suffixes
   * the synthetic row "(linked)" so the two can be told apart.
   */
  private configRow(rowName: string): Locator {
    return this.page.locator('tbody tr[data-row-id]').filter({
      has: this.page
        .locator('td[data-cell-id$="_name"]')
        .filter({ hasText: new RegExp(`^\\s*${escapeForRegExp(rowName)}\\s*$`) }),
    });
  }

  /** Every Name cell on the Configuration tab, in row order. */
  private get configNameCells(): Locator {
    return this.page.locator('tbody tr[data-row-id] td[data-cell-id$="_name"]');
  }

  /**
   * The cell where `rowName` meets `experimentId`.
   *
   * Resolved in two hops because the Configuration table's row ids are table
   * indices, not entity ids: the row is identified by its name, its id is read
   * back, and the cell is then addressed by `<rowId>_<experimentId>`. Both
   * lookups assert they resolved to exactly one element, so an ambiguous match
   * fails here rather than quietly asserting against the wrong experiment.
   */
  private async configCell(rowName: string, experimentId: string): Promise<Locator> {
    await this.configTableSettled();
    const row = this.configRow(rowName);
    await expect(row, `Configuration row named "${rowName}"`).toHaveCount(1);
    const rowId = await row.getAttribute('data-row-id');
    const cell = this.page.locator(`td[data-cell-id="${rowId}_${experimentId}"]`);
    await expect(
      cell,
      `"${rowName}" cell for experiment ${experimentId}`,
    ).toHaveCount(1);
    return cell;
  }

  /**
   * Wait for the Configuration table to have finished its skeleton render.
   *
   * The tab mounts with `showSkeleton` while the by-id experiment reads are in
   * flight, and the skeleton rows carry no `data-cell-id` — so a row lookup
   * that ran against it would report "no such row" for a row that simply had
   * not arrived yet.
   */
  private async configTableSettled(): Promise<void> {
    await expect
      .poll(
        async () =>
          (await this.configNameCells.count()) > 0 ||
          (await this.page.getByText(/no (search results|configuration)/i).count()) > 0,
        { message: 'the Configuration table rendered its rows or its empty state' },
      )
      .toBe(true);
  }

  /**
   * The score column header is a sticky, overlay-covered element that a direct
   * click can't reliably hit; the grid instead reads sort state from the
   * `sorting` query param (the same the header click writes). Driving sort via
   * the URL exercises the real server-side sort path deterministically and
   * still asserts on the rendered row order.
   */
  async sortByScoreDescending(metricName: string): Promise<void> {
    await this.sortByColumn(`feedback_scores_${metricName}`, 'desc');
  }

  /**
   * Sorts the grid by an arbitrary column id, in either direction.
   *
   * `columnId` is the id the table uses in its own `sorting` state — the same
   * value a header click writes — so a dynamic JSON column is addressed exactly
   * as the grid addresses it: `output.<key>`, `data.<key>`, `metadata.<key>`.
   * The front end maps that id to the backend `sorting` field on the wire, so
   * driving the query param exercises the real serialise → sort → render path,
   * including the `+`-encoding of a key containing a space.
   *
   * Driven through the URL rather than by clicking the header for the reason
   * given on sortByScoreDescending above: the header is sticky and overlaid by
   * the statistics sub-row, so a click lands unreliably.
   */
  async sortByColumn(columnId: string, direction: 'asc' | 'desc'): Promise<void> {
    await test.step(`sort the grid by "${columnId}" ${direction}ending`, async () => {
      const url = new URL(this.page.url());
      url.searchParams.set(
        'sorting',
        JSON.stringify([{ id: columnId, desc: direction === 'desc' }]),
      );
      await this.page.goto(url.toString());
      await this.itemRows.first().waitFor({ state: 'visible' });
    });
  }

  /** Dataset-item ids in current row order, top to bottom. */
  async itemRowOrder(): Promise<string[]> {
    return test.step('read the current row order', async () => {
      const ids = await this.itemRows.evaluateAll((rows) =>
        rows.map((r) => r.getAttribute('data-row-id') ?? ''),
      );
      return ids;
    });
  }

  /**
   * Add one filter through the FiltersButton popover, and return the row total
   * the grid received for it.
   *
   * Driven through the real popover rather than the `filters` query param —
   * unlike `sorting`, the filter's wire shape is assembled by the control
   * itself (column id, type and the operator it defaults to), so a spec that
   * hand-wrote the param would be asserting its own guess at that shape rather
   * than the one a user produces.
   *
   * Two things this has to get right, both of which cost an exploration pass:
   *  - the popover COMMITS on click-outside and DISCARDS on Escape, so
   *    dismissing it the obvious way leaves the view unfiltered — and a spec
   *    that then exported would assert happily against 250 rows;
   *  - the filter applies live as the value is typed, so the settle point is
   *    the grid's own data response carrying the final value, not the popover
   *    closing.
   *
   * The total comes from that response because the grid is virtualised: only
   * the rows in view carry a `data-row-id`, so counting the DOM would report
   * the viewport, not the result set.
   */
  async addGridFilter(column: string, value: string): Promise<number> {
    return test.step(`filter the grid where "${column}" contains "${value}"`, async () => {
      await this.filtersButton.click();

      const columnSelect = this.page.locator(
        'button[role="combobox"]:has([data-testid="filter-column"])',
      );
      await columnSelect.click();
      await this.page.getByRole('option', { name: column, exact: true }).click();

      // The grid's own row read, not one of the sibling column/statistics calls
      // that carry the same `filters` param and answer without a `total` —
      // hence pathname equality rather than a substring match.
      const settled = this.page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname.endsWith('/items/experiments/items') &&
          decodeURIComponent(response.url()).includes(`"value":"${value}"`) &&
          response.ok(),
        { timeout: FILTER_SETTLE_TIMEOUT_MS },
      );

      await this.page.locator('input[placeholder="value"]').fill(value);
      // Commit by clicking outside. The page heading is inert and always present.
      await this.compareHeading.click();

      const body: unknown = await (await settled).json();
      const total = (body as { total?: unknown }).total;
      if (typeof total !== 'number') {
        throw new Error(
          'CompareExperimentsPage.addGridFilter: the filtered read answered without a total — ' +
            'cannot tell a narrowed result set from an unfiltered one.',
        );
      }
      await this.page
        .locator('tbody tr[data-row-id], tbody tr[data-testid="no-data-row"]')
        .first()
        .waitFor({ state: 'visible' });
      return total;
    });
  }

  /**
   * REPLACE the grid's filters with exactly one, driven through the real
   * popover, and return BOTH reads it provokes: the row total and the column
   * statistics.
   *
   * Separate from `addGridFilter`, which it deliberately does not alter:
   *
   *  - `addGridFilter` waits only for `/items/experiments/items` and says so
   *    ("not one of the sibling column/statistics calls"). That is the right
   *    settle for a spec about which ROWS a filter selects, and it is exactly
   *    why a failing or blank statistics answer leaves the suite green — the
   *    gap opik#9618 (OPIK-6915) is about. This one waits for both and hands
   *    the caller the stats body, so the two can be compared.
   *  - it only reaches a column's DEFAULT operator with a typed value, so
   *    `>=` and the no-value `is empty` are unreachable through it, and the
   *    `Feedback scores` key — a score-name dropdown here, not a text box —
   *    cannot be set at all.
   *
   * **Replace, not add.** The popover accumulates rows, so applying five
   * filters in turn through `addGridFilter` would end up asserting a
   * conjunction of all five. "Clear all" then "Add filter" is the only route
   * back to exactly one row: clearing while the popover is OPEN leaves it with
   * none (the re-seed effect runs on close), which is also what makes the
   * intervening unfiltered read harmless — it carries no `filters` param and
   * so cannot satisfy the predicate below.
   *
   * `field` and `operator` are the WIRE values, and passing them is not
   * restating the caller's own intent: they are the predicate the two
   * responses are matched on, so a popover that built the filter for a
   * different column or operator times out here instead of answering a
   * question nobody asked. `value` joins the predicate when present, because
   * the filter applies live as the value is typed and an intermediate keystroke
   * is a legitimate response for the same field and operator.
   */
  async applyGridFilter(spec: {
    /** The option label the popover's column list renders, e.g. `bucket (Dataset)`. */
    column: string;
    /** The filter field as it travels on the wire, e.g. `data.bucket`. */
    field: string;
    /** The operator's label in the dropdown, which is also its wire value (`contains`, `>=`, `is empty`). */
    operator: string;
    /** The wire operator, when it differs from the label — `is empty` is sent as `is_empty`. */
    wireOperator?: string;
    /** The score name, for a `Feedback scores` filter. Chosen from a dropdown, not typed. */
    key?: string;
    /** Omitted for a no-value operator; a no-value filter completes on the operator alone. */
    value?: string;
  }): Promise<{ total: number; stats: Array<{ name: string; type: string; value: unknown }> }> {
    const described = `${spec.column} ${spec.operator}${spec.value === undefined ? '' : ` ${spec.value}`}`;
    return test.step(`filter the grid where ${described}`, async () => {
      const wireOperator = spec.wireOperator ?? spec.operator;

      await this.filtersButton.click();
      await this.page.getByRole('button', { name: 'Clear all', exact: true }).click();
      await this.page.getByRole('button', { name: 'Add filter', exact: true }).click();

      // Both waiters armed before the first choice that could complete the
      // filter. A no-value operator completes on the operator click alone, so
      // arming them after it would miss the only response there is.
      const carriesFilter = (url: string): boolean => {
        const filters = new URL(url).searchParams.get('filters');
        if (filters === null) return false;
        const decoded = decodeURIComponent(filters);
        return (
          decoded.includes(`"field":"${spec.field}"`) &&
          decoded.includes(`"operator":"${wireOperator}"`) &&
          (spec.value === undefined || decoded.includes(`"value":"${spec.value}"`)) &&
          (spec.key === undefined || decoded.includes(`"key":"${spec.key}"`))
        );
      };
      const rowsRead = this.page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname.endsWith('/items/experiments/items') &&
          carriesFilter(response.url()) &&
          response.ok(),
        { timeout: FILTER_SETTLE_TIMEOUT_MS },
      );
      // Not `response.ok()`: a stats call that answers 500 under one filter
      // shape is the finding, so the status has to reach the caller rather than
      // be waited past until the step times out on something else.
      const statsRead = this.page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname.endsWith('/items/experiments/items/stats') &&
          carriesFilter(response.url()),
        { timeout: FILTER_SETTLE_TIMEOUT_MS },
      );

      const columnSelect = this.page.locator(
        'button[role="combobox"]:has([data-testid="filter-column"])',
      );
      await expect(columnSelect, 'exactly one filter row to fill in').toHaveCount(1);
      await columnSelect.click();
      await this.page.getByRole('option', { name: spec.column, exact: true }).click();

      if (spec.key !== undefined) {
        // The `Feedback scores` row's key is `ExperimentsFeedbackScoresSelect`,
        // a score-name dropdown, so the key is CHOSEN and the list of choices
        // is itself part of what this exercises — a score the comparison never
        // recorded is not offered. Addressed as the filter row's combobox that
        // is neither the column nor the operator one, rather than by position:
        // the three sit in two cells whose order the row component decides.
        const keySelect = this.page.locator(
          'button[role="combobox"]:not(:has([data-testid="filter-column"]))' +
            ':not(:has([data-testid="filter-operator"]))',
        );
        await expect(keySelect, `exactly one key selector for "${spec.column}"`).toHaveCount(1);
        await keySelect.click();
        await this.page.getByRole('option', { name: spec.key, exact: true }).click();
      }

      const operatorSelect = this.page.locator(
        'button[role="combobox"]:has([data-testid="filter-operator"])',
      );
      await expect(operatorSelect, 'exactly one operator selector').toHaveCount(1);
      await operatorSelect.click();
      await this.page.getByRole('option', { name: spec.operator, exact: true }).click();

      if (spec.value !== undefined) {
        // One box, whichever row type rendered it: a dictionary row stamps
        // `filter-dictionary-value-input`, a string row `filter-string-input`.
        const valueBox = this.page
          .getByTestId('filter-dictionary-value-input')
          .or(this.page.getByTestId('filter-string-input'));
        await expect(valueBox, 'exactly one value box').toHaveCount(1);
        await valueBox.fill(spec.value);
      }

      // Commit by clicking outside — the popover COMMITS on click-outside and
      // DISCARDS on Escape. The page heading is inert and always present.
      await this.compareHeading.click();

      const body: unknown = await (await rowsRead).json();
      const total = (body as { total?: unknown }).total;
      if (typeof total !== 'number') {
        throw new Error(
          'CompareExperimentsPage.applyGridFilter: the filtered read answered without a total — ' +
            'cannot tell a narrowed result set from an unfiltered one.',
        );
      }

      const statsResponse = await statsRead;
      if (!statsResponse.ok()) {
        throw new Error(
          `CompareExperimentsPage.applyGridFilter: the statistics read for ${described} ` +
            `answered ${statsResponse.status()}: ${(await statsResponse.text()).slice(0, 300)}`,
        );
      }
      const statsBody = (await statsResponse.json()) as { stats?: unknown };
      if (!Array.isArray(statsBody.stats)) {
        throw new Error(
          `CompareExperimentsPage.applyGridFilter: the statistics read for ${described} ` +
            `answered 200 without a \`stats\` array: ${JSON.stringify(statsBody).slice(0, 200)}`,
        );
      }

      await this.page
        .locator('tbody tr[data-row-id], tbody tr[data-testid="no-data-row"]')
        .first()
        .waitFor({ state: 'visible' });

      return {
        total,
        stats: statsBody.stats as Array<{ name: string; type: string; value: unknown }>,
      };
    });
  }

  /**
   * The statistics line the grid renders under one column's header, as ONE
   * exact string — the aggregation it chose followed by the formatted amount,
   * e.g. `p501.5s` for a 1500 ms p50, or `-` for a column the answer carries no
   * statistic for.
   *
   * Exact rather than a substring: `toContainText('1.5s')` would be satisfied
   * by `11.5s`, and the aggregation prefix is itself a claim — `HeaderStatistic`
   * defaults a PERCENTAGE stat to `p50` and an AVG one to `avg`, so the prefix
   * says which number the cell is showing. The two spans the markup splits it
   * across carry no separator, which is why the expected string has none.
   *
   * `columnId` is the TanStack column id as stamped into `data-header-id`, with
   * dots replaced — `duration`, `feedback_scores_<name>`, `data_<field>` — the
   * same spelling `readDatasetCellText` and `scoreColumnMetricNames` use.
   *
   * The statistic itself carries no testid of its own, so it is addressed as
   * the last child of `HeaderWrapper`'s `data-header-wrapper` element, which
   * renders exactly two: the column name and then the statistic. A
   * `data-testid` on the statistic row would be the better handle and belongs
   * in the frontend — but a release-time spec runs against a DEPLOYED build, so
   * one added here would not exist in the bundle under test and would make the
   * spec unrunnable rather than more stable.
   */
  columnStatistic(columnId: string): Locator {
    return this.page.locator(
      `th[data-header-id="${columnId}"] [data-header-wrapper="true"] > div:last-child`,
    );
  }

  /**
   * How many rows the grid currently has in the DOM.
   *
   * The table is virtualised, so this is the viewport rather than the result
   * set — only assert on it when the view has been narrowed to fewer rows than
   * a screen holds.
   */
  async expectRenderedRowCount(expected: number): Promise<void> {
    await test.step(`the grid renders ${expected} row(s)`, async () => {
      await expect(this.itemRows, 'rendered comparison rows').toHaveCount(expected);
    });
  }

  /** Tick the select checkbox on each named row, addressed by dataset-item id. */
  async selectRows(datasetItemIds: string[]): Promise<void> {
    await test.step(`select ${datasetItemIds.length} row(s)`, async () => {
      for (const id of datasetItemIds) {
        const checkbox = this.rowCheckbox(id);
        await expect(checkbox, `select checkbox for row ${id}`).toHaveCount(1);
        await checkbox.click();
        await expect(checkbox, `row ${id} after ticking`).toBeChecked();
      }
    });
  }

  /** Untick the select checkbox on each named row. */
  async deselectRows(datasetItemIds: string[]): Promise<void> {
    await test.step(`deselect ${datasetItemIds.length} row(s)`, async () => {
      for (const id of datasetItemIds) {
        const checkbox = this.rowCheckbox(id);
        await expect(checkbox, `select checkbox for row ${id}`).toHaveCount(1);
        await checkbox.click();
        await expect(checkbox, `row ${id} after unticking`).not.toBeChecked();
      }
    });
  }

  /**
   * The control exists and is offered.
   *
   * Two different reasons it can be disabled, and the message says so because
   * only one of them is a bug: the `export_enabled` service toggle is off for
   * this deployment (it varies — the sibling `dataset_export_enabled` ships off
   * in OSS), or the result set is past `EXPORT_ROW_LIMIT`.
   */
  async expectExportEnabled(): Promise<void> {
    await test.step('the export control is offered', async () => {
      await expect(this.exportButton, 'export button').toHaveCount(1);
      await expect(
        this.exportButton,
        'export button — if this is disabled, check the `export_enabled` service toggle on this deployment and that the view is under EXPORT_ROW_LIMIT before assuming the export is broken',
      ).toBeEnabled();
    });
  }

  /**
   * Export the current view as JSON and return the parsed file.
   *
   * The file, not the page: the export is built in the tab and handed to the
   * browser as a download, so the only way to tell "the file holds every row"
   * from "the file holds the page on screen" is to read the bytes on disk.
   *
   * With nothing selected the export re-reads the whole result set untruncated
   * before writing anything, so the click can outlive the default action budget
   * on a large comparison.
   */
  async exportAsJson(): Promise<Record<string, unknown>[]> {
    return test.step('export the view as JSON and read the downloaded file', async () => {
      await this.exportButton.click();
      const menuItem = this.page.getByRole('menuitem', { name: 'Export as JSON' });
      await expect(menuItem, 'Export as JSON menu item').toBeEnabled();

      const [download] = await Promise.all([
        this.page.waitForEvent('download', { timeout: EXPORT_TIMEOUT_MS }),
        menuItem.click(),
      ]);

      const path = await download.path();
      const parsed: unknown = JSON.parse(await fs.readFile(path, 'utf-8'));
      if (!Array.isArray(parsed)) {
        throw new Error(
          `CompareExperimentsPage.exportAsJson: expected an array, got ${typeof parsed}`,
        );
      }
      return parsed as Record<string, unknown>[];
    });
  }

  /**
   * A row's Name cell — the experiment-name column, pinned left since opik#8510.
   *
   * `experiment_name` is the column id `ExperimentItemsTab` pins alongside
   * `select`, so this is also the cell that carries `comet-pinned-last-left`.
   */
  experimentNameCell(datasetItemId: string): Locator {
    return this.page.locator(`td[data-cell-id="${datasetItemId}_experiment_name"]`);
  }

  /**
   * Every cell the table marks as the LAST left-pinned one — the column that has
   * to draw the border separating the frozen columns from the scrolling ones.
   *
   * By the class rather than a geometric guess, because the class IS the
   * contract: `getCommonPinningClasses` stamps `comet-pinned-last-left` on
   * whichever pinned column is last, and `main.scss` hangs the inset box-shadow
   * off it. Header row included, which is why callers assert a count of rows + 1.
   */
  get pinnedLastLeftCells(): Locator {
    return this.page.locator('.comet-pinned-last-left');
  }

  /**
   * The left edge of each named row's Name cell, in viewport coordinates.
   *
   * The left edge and not the whole box: width and height move with the row
   * height and the column resizer, and neither is what pinning is about — a
   * sticky column is one whose x does not change when the grid scrolls under it.
   */
  async readNameCellLeftEdges(datasetItemIds: string[]): Promise<number[]> {
    return test.step('read the Name cells\' left edges', async () => {
      const edges: number[] = [];
      for (const id of datasetItemIds) {
        const cell = this.experimentNameCell(id);
        await expect(cell, `exactly one Name cell for row ${id}`).toHaveCount(1);
        const box = await cell.boundingBox();
        if (box === null) {
          throw new Error(
            `CompareExperimentsPage.readNameCellLeftEdges: the Name cell for row ${id} has no ` +
              'layout box, so it is not rendered — there is no pinning to assert.',
          );
        }
        edges.push(box.x);
      }
      return edges;
    });
  }

  /**
   * The column ids whose header is currently inside the grid's horizontal
   * viewport, in document order.
   *
   * This is how a scroll is PROVEN rather than assumed. Asserting the Name cells
   * held their x is vacuous on a grid that never moved — and a grid narrower
   * than its container, or one whose columns all fit, never moves. Comparing the
   * set of headers on screen before and after says the columns really slid past.
   *
   * A header counts as on screen when it overlaps the scroll container's own box,
   * not the window's: the container is what scrolls, and the pinned columns sit
   * inside it.
   */
  async readHeaderIdsInView(): Promise<string[]> {
    return test.step('read the column headers currently in view', async () => {
      const wrapper = this.gridWrapper;
      await expect(wrapper, 'exactly one grid table wrapper').toHaveCount(1);
      return wrapper.evaluate((el) => {
        const scroller = findHorizontalScroller(el);
        const bounds = scroller.getBoundingClientRect();
        return Array.from(el.querySelectorAll<HTMLElement>('th[data-header-id]'))
          .filter((header) => {
            const box = header.getBoundingClientRect();
            return box.width > 0 && box.right > bounds.left && box.left < bounds.right;
          })
          .map((header) => header.getAttribute('data-header-id') ?? '');

        function findHorizontalScroller(from: Element): Element {
          for (let node: Element | null = from.parentElement; node; node = node.parentElement) {
            if (node.scrollWidth > node.clientWidth) return node;
          }
          throw new Error(
            'CompareExperimentsPage: no horizontally scrollable ancestor above ' +
              '[data-table-wrapper] — the grid has no overflow, so there is no scroll to drive.',
          );
        }
      });
    });
  }

  /**
   * Scroll the grid all the way right, and report how far it actually went.
   *
   * Anchored on `[data-table-wrapper]` — the attribute
   * `PageBodyStickyTableWrapper` sets, already the estate's handle for this grid
   * (see `PlaygroundPage.hasBlankBandAboveRows`) — and then resolved to whichever
   * ancestor actually overflows. The compare grid does NOT scroll inside a
   * wrapper of its own: it is laid out `min-w-fit` and the whole PAGE BODY
   * scrolls around it, and that container is an unlabelled `div`. Walking up to
   * the first ancestor whose `scrollWidth` exceeds its `clientWidth` names it by
   * the property under test instead of by a structural path that would break the
   * next time the layout gains a wrapper.
   *
   * Driven by assigning `scrollLeft` rather than a wheel gesture: a wheel event
   * has to land on the right element and its delta is a guess at how far the
   * columns extend, whereas `scrollWidth` is the answer. The returned distance
   * lets the caller fail loudly when the grid had nothing to scroll — which is
   * the one way the pinning assertion could pass while testing nothing.
   */
  async scrollGridToEnd(): Promise<number> {
    return test.step('scroll the grid to its right-hand end', async () => {
      const wrapper = this.gridWrapper;
      await expect(wrapper, 'exactly one grid table wrapper').toHaveCount(1);
      const scrolled = await wrapper.evaluate((el) => {
        for (let node = el.parentElement; node !== null; node = node.parentElement) {
          if (node.scrollWidth > node.clientWidth) {
            node.scrollLeft = node.scrollWidth;
            return node.scrollLeft;
          }
        }
        return 0;
      });
      if (scrolled > 0) {
        // The assignment lands synchronously, but the page body's own
        // `data-scrolled-right` flag — and with it the sticky columns' settled
        // paint — is toggled in a requestAnimationFrame callback. Waiting on the
        // flag is what keeps the geometry read below out of the same frame as the
        // scroll.
        await expect(
          this.page.locator('[data-scrolled-right]'),
          'the page body reports itself scrolled right',
        ).toHaveCount(1);
      }
      return scrolled;
    });
  }

  /** The grid's own wrapper element, inside whichever container scrolls it. */
  private get gridWrapper(): Locator {
    return this.page.locator('[data-table-wrapper]');
  }

  /**
   * One experiment's band inside a row, as a public handle — the element
   * `VerticallySplitCellWrapper` paints on hover.
   *
   * `columnId` defaults to the pinned Name column because that is where a
   * reader's eye is when they hover a sub-row, and it is the cell whose border
   * the hover background could paint over.
   */
  subRow(datasetItemId: string, experimentIndex: number, columnId = 'experiment_name'): Locator {
    return this.splitBand(datasetItemId, experimentIndex, columnId);
  }

  /**
   * Hover one experiment's sub-row and report the background colour of every
   * band in the same cell, indexed by experiment position.
   *
   * Both at once because isolation is a comparison: the hovered band lighting up
   * is only interesting next to a sibling that did not. Read as the COMPUTED
   * style rather than the inline one the handler writes, so a value the browser
   * refused (a bad custom property, say) fails here instead of being read back
   * out of the attribute that set it.
   */
  async hoverSubRowAndReadBandColours(
    datasetItemId: string,
    experimentIndex: number,
    experimentCount: number,
  ): Promise<string[]> {
    return test.step(
      `hover sub-row #${experimentIndex} of row ${datasetItemId} and read every band's background`,
      async () => {
        const hovered = this.subRow(datasetItemId, experimentIndex);
        await expect(hovered, `sub-row #${experimentIndex} of row ${datasetItemId}`).toHaveCount(1);
        await hovered.hover();

        const colours: string[] = [];
        for (let index = 0; index < experimentCount; index++) {
          const band = this.subRow(datasetItemId, index);
          await expect(band, `sub-row #${index} of row ${datasetItemId}`).toHaveCount(1);
          colours.push(
            await band.evaluate((el) => getComputedStyle(el).backgroundColor),
          );
        }
        return colours;
      },
    );
  }

  /**
   * The computed `box-shadow` of a row's pinned Name cell AND of each
   * experiment band inside it.
   *
   * Both, because the border they draw is the same border and only one of them
   * is new. The `td` has carried the inset shadow since pinning existed; opik#8510
   * extends the rule to `.comet-pinned-last-left [data-virtual-row-id]` as well,
   * because an inset shadow paints BENEATH its element's children — so a hovered
   * band with a background of its own would cover the cell's border unless the
   * band draws one too. Reading only the `td` would assert the half that never
   * changed.
   */
  async readNameCellBorders(
    datasetItemId: string,
    experimentCount: number,
  ): Promise<{ cell: string; bands: string[] }> {
    return test.step(`read the pinned Name column's borders for row ${datasetItemId}`, async () => {
      const cell = this.experimentNameCell(datasetItemId);
      await expect(cell, `exactly one Name cell for row ${datasetItemId}`).toHaveCount(1);
      const bands: string[] = [];
      for (let index = 0; index < experimentCount; index++) {
        const band = this.subRow(datasetItemId, index);
        await expect(band, `sub-row #${index} of row ${datasetItemId}`).toHaveCount(1);
        bands.push(await band.evaluate((el) => getComputedStyle(el).boxShadow));
      }
      return {
        cell: await cell.evaluate((el) => getComputedStyle(el).boxShadow),
        bands,
      };
    });
  }

  /**
   * Every metric that has a feedback-score COLUMN on the Results grid, in
   * document order.
   *
   * Read off the headers rather than the cells because "the column exists" is
   * the claim — a run whose metrics all wrote under one name, or under a name
   * nobody expected, differs from a correct one by which columns are here, not
   * by what any single cell holds.
   */
  async scoreColumnMetricNames(): Promise<string[]> {
    return test.step('read the feedback-score column headers', async () => {
      const prefix = 'feedback_scores_';
      const ids = await this.page
        .locator(`th[data-header-id^="${prefix}"]`)
        .evaluateAll((headers) =>
          headers.map((h) => h.getAttribute('data-header-id') ?? ''),
        );
      return ids.map((id) => id.slice(prefix.length));
    });
  }

  /**
   * One metric's score for one dataset item, in SINGLE-experiment mode.
   *
   * Separate from `readItemScore`, which addresses a vertically-split band and
   * so only exists when two or more experiments share a row. With one
   * experiment the grid renders an ordinary cell and there is no band to index.
   *
   * Counted rather than waited for visible, the way `readDatasetCellText` is:
   * the grid scrolls horizontally, so a column further right than the viewport
   * is in the DOM and correct while never being `toBeVisible()`. Requiring
   * visibility here would fail on column position rather than on the score.
   */
  async readSingleExperimentItemScore(datasetItemId: string, metricName: string): Promise<number> {
    return test.step(`read ${metricName} for item ${datasetItemId}`, async () => {
      const cell = this.page.locator(
        `td[data-cell-id="${datasetItemId}_feedback_scores_${metricName}"]`,
      );
      await expect(cell, `"${metricName}" score cell for item ${datasetItemId}`).toHaveCount(1);
      const text = ((await cell.textContent()) ?? '').trim();
      const value = parseFloat(text);
      if (Number.isNaN(value)) {
        throw new Error(
          `CompareExperimentsPage.readSingleExperimentItemScore: could not parse "${text}" ` +
            `as ${metricName} for item ${datasetItemId}`,
        );
      }
      return value;
    });
  }

  /**
   * The rendered text of one trace-sourced column's cell, in SINGLE-experiment
   * mode.
   *
   * Not `readItemOutput`, which addresses a `data-virtual-row-id` band inside
   * the cell: the grid splits a cell into one band per compared experiment only
   * when there is more than one, so with a single experiment that band does not
   * exist and the value is rendered directly in the `td`. Calling the band
   * reader here fails on a missing element against a perfectly healthy grid.
   *
   * `columnId` is the table's own column id — `output_output`, `duration`,
   * `total_estimated_cost` — as stamped into `data-cell-id`.
   */
  async readSingleExperimentCellText(datasetItemId: string, columnId: string): Promise<string> {
    return test.step(`read the "${columnId}" cell for item ${datasetItemId}`, async () => {
      const cell = this.page.locator(`td[data-cell-id="${datasetItemId}_${columnId}"]`);
      await expect(cell, `"${columnId}" cell for item ${datasetItemId}`).toHaveCount(1);
      return ((await cell.textContent()) ?? '').trim();
    });
  }

  /** The rendered text of one dataset column's cell — what the user actually sees. */
  async readDatasetCellText(datasetItemId: string, field: string): Promise<string> {
    return test.step(`read the on-screen "${field}" cell for item ${datasetItemId}`, async () => {
      // TanStack derives a column id from the accessor key by replacing dots,
      // so the `data.detail` column is addressed as `data_detail` here while
      // `sorting` and `filters` still take `data.detail` (see sortByColumn).
      const cell = this.page.locator(
        `td[data-cell-id="${datasetItemId}_data_${field}"]`,
      );
      await expect(cell, `"${field}" cell for item ${datasetItemId}`).toHaveCount(1);
      return ((await cell.textContent()) ?? '').trim();
    });
  }

  /**
   * The export trigger, addressed by its Download icon.
   *
   * No `data-testid` and no accessible name: the control is an icon-only button
   * whose only label is a hover tooltip, which contributes nothing to the
   * accessibility tree. A `data-testid` belongs on `ExportToButton` — it is not
   * added here because these specs are verified against a pre-built deployment
   * of the PR under test, where a front-end attribute added alongside them
   * would not exist. The count assertion in `expectExportEnabled` keeps the
   * match honest if a second download control ever joins the panel.
   */
  private get exportButton(): Locator {
    return this.page.locator('button:has(svg.lucide-download)');
  }

  /** The FiltersButton trigger — icon-only, labelled only by a hover tooltip. */
  private get filtersButton(): Locator {
    return this.page.locator('button:has(svg.lucide-filter)');
  }

  private rowCheckbox(datasetItemId: string): Locator {
    return this.page
      .locator(`tbody tr[data-row-id="${datasetItemId}"]`)
      .getByRole('checkbox', { name: 'Select row' });
  }

  private get compareHeading(): Locator {
    return this.page.getByRole('heading', { level: 1 });
  }

  /** The "Baseline of X compared against Y" summary row (compare mode only). */
  private get compareSummary(): Locator {
    return this.page.locator('div').filter({ hasText: /^Baseline of/ }).last();
  }

  private get itemRows(): Locator {
    return this.page.locator('tbody tr[data-row-id]');
  }

  /**
   * A per-experiment band inside a vertically-split grid cell. `columnId` is the
   * table column id (e.g. `feedback_scores_equals_metric`, `output_output`);
   * `experimentIndex` is the experiment's position in the `experiments` query
   * array, which is the order the bands render in.
   */
  private splitBand(datasetItemId: string, experimentIndex: number, columnId: string): Locator {
    const cell = this.page.locator(`td[data-cell-id="${datasetItemId}_${columnId}"]`);
    return cell.locator(`div[data-virtual-row-id="${datasetItemId}-${experimentIndex}"]`);
  }

  private configHeader(experimentId: string): Locator {
    return this.page.locator(`th[data-header-id="${experimentId}"]`);
  }

  /** A compared experiment's section in the row-detail panel, keyed by its h2 name. */
  private panelExperimentSection(experimentName: string): Locator {
    return this.page
      .getByRole('heading', { level: 2, name: experimentName })
      .locator('xpath=ancestor::*[.//table][1]');
  }
}
