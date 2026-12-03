import { test, expect, type Page, type Locator } from '@playwright/test';
import { loadEnvConfig } from '../config/env.config';
import { TracePanelPage } from './trace-panel.page';
import { ThreadPanelPage } from './thread-panel.page';
import { AddToDatasetDialogPage } from './add-to-dataset-dialog.page';
import { AddToTestSuiteDialogPage } from './add-to-test-suite-dialog.page';

export type ExplainKind = 'error' | 'duration' | 'cost';

/**
 * The Logs table's row-height setting — `ROW_HEIGHT` in
 * apps/opik-frontend/src/types/shared.ts, labelled Compact / Medium / Detailed
 * in the selector.
 *
 * It matters to more than line count: cells switch RENDER PATH on it. At
 * small/medium a feedback score's reason goes into a hover tooltip; at large it
 * is written inline into the cell (`FeedbackScoreCell`), which is a different
 * element with a different white-space rule.
 */
export type LogsRowHeight = 'small' | 'medium' | 'large';

/**
 * One filter as the Logs URL carries it (`traces_filters` / `spans_filters`).
 *
 * Every field is optional because the shape is what is under test: a quick
 * filter on a span's `provider` must produce a `string` filter with NO `key`,
 * while one on a metadata attribute must produce a `dictionary` filter WITH
 * one. A type that required `key` could not express the first, and a spec
 * reading through it could not tell the two apart.
 */
export type LogsUrlFilter = {
  id?: string;
  field?: string;
  type?: string;
  key?: string;
  operator?: string;
  value?: string;
};

/**
 * Which of the three Logs tabs' filter state a read is about.
 *
 * All three mount the same `FilterChipBar` over their own `useFilterChips`, and
 * the two things a spec reads back are keyed by the tab in the same shape: the
 * URL carries `<scope>_filters` and localStorage carries
 * `chips:pinnedConfig:logs.<scope>`. Threads is in the union because the
 * `comments` chip (opik#8724) is defined on the Threads tab as well as on
 * Traces, and the whole point of that filter is that the two tabs answer
 * DIFFERENT questions — so a spec about it has to be able to read either.
 */
export type LogsFilterScope = 'traces' | 'spans' | 'threads';

// Maps an explain kind to the Traces table column id (used in data-cell-id)
// and the owl trigger's aria-label, per apps/opik-frontend/src/plugins/comet/explain/registry.ts.
const EXPLAIN_COLUMN: Record<ExplainKind, string> = {
  error: 'error_info',
  duration: 'duration',
  cost: 'total_estimated_cost',
};
const EXPLAIN_LABEL: Record<ExplainKind, string> = {
  error: 'Explain error',
  duration: 'Explain duration',
  cost: 'Explain cost',
};

export class LogsPage {
  private projectId: string | null = null;

  constructor(private readonly page: Page) {}

  async goto(projectId: string, opts: { rowHeight?: LogsRowHeight } = {}): Promise<void> {
    return test.step(
      `Open Logs for project ${projectId}${opts.rowHeight ? ` at ${opts.rowHeight} row height` : ''}`,
      async () => {
        this.projectId = projectId;
        const env = loadEnvConfig();
        const query = opts.rowHeight ? `?height=${opts.rowHeight}` : '';
        await this.page.goto(
          `${env.baseUrl}/${env.workspace}/projects/${projectId}/logs${query}`,
        );
      },
    );
  }

  /**
   * Open Logs with the Spans tab active, optionally at a chosen page size and
   * date range.
   *
   * `size` and `timeRange` are the table's own URL query params (`size` and
   * `time_range`, see TracesSpansTab and MetricDateRangeSelect). Both are also
   * persisted in localStorage, so a spec that depends on either must state it
   * rather than inherit whatever the profile last stored.
   *
   * There is deliberately no `page` option. The table reads `page` from the URL
   * too, but `DataTablePagination` resets it to 1 whenever
   * `(page - 1) * size > total` — and `total` is 0 until the count query lands,
   * so a deep link to page 2 always bounces back to page 1. Paging is done by
   * clicking, through `goToNextPage()`.
   */
  async gotoSpans(
    projectId: string,
    opts: { size?: number; timeRange?: string; search?: string } = {},
  ): Promise<void> {
    return test.step(`Open Logs (Spans) for project ${projectId}`, async () => {
      this.projectId = projectId;
      const env = loadEnvConfig();
      const params = new URLSearchParams({ logsType: 'spans' });
      if (opts.size !== undefined) params.set('size', String(opts.size));
      if (opts.timeRange !== undefined) params.set('time_range', opts.timeRange);
      // `<type>_search`, not `search`: TracesSpansTab names the param after the
      // active tab (`useQueryParam(`${type}_search`)`), so a bare `search=` is
      // accepted by the router, changes nothing, and leaves a spec asserting
      // over an unfiltered table while believing it filtered.
      if (opts.search !== undefined) params.set('spans_search', opts.search);
      await this.page.goto(
        `${env.baseUrl}/${env.workspace}/projects/${projectId}/logs?${params}`,
      );
    });
  }

  /**
   * Open Logs with the Traces tab active, optionally at a chosen date range.
   *
   * The sibling of `gotoSpans` and `gotoThreads`, and not the same thing as
   * `goto()`: that one states no `logsType` at all, so the active tab is
   * whatever localStorage last persisted for the project — and a bare `/logs`
   * on a fresh profile resolves to Threads, not Traces (`useLogsType`). A spec
   * about the Traces table has to say so.
   *
   * `timeRange` is the page's own `time_range` query param, the same one the
   * other two take. It is also persisted per project, and it decides whether
   * the read is windowed at all — so an unstated range is whichever one the
   * profile last stored.
   *
   * `size` is the table's page size, as `gotoSpans` already takes it. Worth
   * stating for the same reason `timeRange` is: the page keeps it in
   * localStorage as well as in the URL and syncs the two on init
   * (`useQueryParamAndLocalStorageState`), so a spec that wants its whole seed
   * on one page has to say how big a page is rather than inherit whatever the
   * profile last stored.
   */
  async gotoTraces(
    projectId: string,
    opts: { timeRange?: string; size?: number } = {},
  ): Promise<void> {
    return test.step(
      `Open Logs (Traces) for project ${projectId}${opts.timeRange ? ` over ${opts.timeRange}` : ''}`,
      async () => {
        this.projectId = projectId;
        const env = loadEnvConfig();
        const params = new URLSearchParams({ logsType: 'traces' });
        if (opts.timeRange !== undefined) params.set('time_range', opts.timeRange);
        if (opts.size !== undefined) params.set('size', String(opts.size));
        await this.page.goto(
          `${env.baseUrl}/${env.workspace}/projects/${projectId}/logs?${params}`,
        );
      },
    );
  }

  /** The Threads/Traces/Spans tab toggle for "Spans". */
  get spansTab(): Locator {
    return this.page.getByRole('radio', { name: 'Spans' });
  }

  /** The Threads/Traces/Spans tab toggle for "Traces". */
  get tracesTab(): Locator {
    return this.page.getByRole('radio', { name: 'Traces' });
  }

  /**
   * Which entity table is on screen, read from the toggle itself.
   *
   * Asserted rather than assumed by every spec that cares: `logsType` is
   * persisted per project in localStorage, so the active tab survives between
   * visits and a spec that inherited it would silently be driving the other
   * table.
   */
  async activeLogsTab(): Promise<'threads' | 'traces' | 'spans'> {
    return test.step('Read which entity tab is active', async () => {
      const checked = async (tab: Locator) =>
        (await tab.getAttribute('aria-checked')) === 'true';
      if (await checked(this.tracesTab)) return 'traces';
      if (await checked(this.spansTab)) return 'spans';
      if (await checked(this.threadsTab)) return 'threads';
      throw new Error('LogsPage.activeLogsTab: no entity toggle reported itself selected');
    });
  }

  /**
   * The filters the URL carries for one of the two tables, parsed.
   *
   * `null` when the param is absent, which is deliberately distinct from `[]`:
   * "the Traces filter was never written" is the assertion that separates a
   * quick filter correctly routed to the Spans table from one that wrote to
   * both, and an empty array would be a write.
   *
   * Read from the URL rather than from the chip bar because the URL is where
   * the filter's wire shape lives — field, type, operator and key, exactly as
   * the table will send them.
   */
  async readUrlFilters(type: LogsFilterScope): Promise<LogsUrlFilter[] | null> {
    return test.step(`Read the ${type} filters from the URL`, async () => {
      const raw = new URL(this.page.url()).searchParams.get(`${type}_filters`);
      if (raw === null) return null;
      return JSON.parse(raw) as LogsUrlFilter[];
    });
  }

  /**
   * Wait until the URL carries filters for `type` that satisfy `predicate`.
   *
   * The quick filter writes the param with `replaceIn`, so there is no
   * navigation to await — the settle point is the param itself holding the
   * expected shape. Polling the parsed value (rather than string-matching the
   * URL) keeps the wait honest about JSON key order and encoding.
   */
  async waitForUrlFilters(
    type: LogsFilterScope,
    predicate: (filters: LogsUrlFilter[]) => boolean,
  ): Promise<LogsUrlFilter[]> {
    return test.step(`Wait for the ${type} filters in the URL`, async () => {
      await expect
        .poll(
          async () => {
            const filters = await this.readUrlFilters(type);
            return filters !== null && predicate(filters);
          },
          { message: `${type}_filters in the URL`, timeout: 15_000 },
        )
        .toBe(true);
      return (await this.readUrlFilters(type))!;
    });
  }

  /**
   * The chip ids currently pinned to one table's chip bar, read from the store
   * that owns them.
   *
   * `null` when nothing has been stored yet, which is the state a chip bar
   * showing its defaults is in — and the precondition that makes "the filter
   * pinned a chip that was not pinned before" mean something. Read from
   * localStorage because the bar renders a chip for a default and for a pinned
   * id identically, so the DOM cannot distinguish "already there" from
   * "just added".
   */
  async readPinnedChipIds(type: LogsFilterScope): Promise<string[] | null> {
    return test.step(`Read the pinned chips stored for the ${type} table`, async () => {
      const key = `chips:pinnedConfig:logs.${type}`;
      const raw = await this.page.evaluate((k) => window.localStorage.getItem(k), key);
      if (raw === null) return null;
      return JSON.parse(raw) as string[];
    });
  }

  /**
   * Switch the entity toggle from whatever is active to Spans, and wait until
   * the toggle itself reports the change.
   *
   * Gated on `aria-checked` rather than on a row appearing: the two views share
   * the same table, so "some row is visible" is satisfied by the view the test
   * just navigated away from.
   */
  async switchToSpans(): Promise<void> {
    return test.step('Switch the Logs entity toggle to Spans', async () => {
      await this.spansTab.click();
      await expect(this.spansTab, 'the Spans toggle is selected').toHaveAttribute(
        'aria-checked',
        'true',
      );
    });
  }

  /**
   * A span row in the Spans view, keyed by span id. Same `data-row-id`
   * contract the traces view uses — the shared DataTable stamps it from the
   * row model — and named separately because a span id and a trace id are
   * different things to assert on.
   */
  spanRow(spanId: string): Locator {
    return this.page.locator(`tr[data-row-id="${spanId}"]`);
  }

  /**
   * Every rendered span row.
   *
   * The same locator as {@link traceRows} and {@link threadRows} — one shared
   * `DataTable` stamps `data-row-id` on whichever entity it is rendering — but
   * named for the Spans tab, for the reason `threadRows` gives: which table is
   * on screen is `activeLogsTab()`'s business, and a spans spec asserts that
   * first.
   */
  get spanRows(): Locator {
    return this.page.locator('tr[data-row-id]');
  }

  /**
   * Wait until the Spans table has settled on exactly `expected` rows,
   * reloading (at most `attempts - 1` times) if it settled on an EMPTY table
   * instead.
   *
   * The Spans listing is rate limited per workspace (`getSpans:{workspaceId}`).
   * When parallel workers have spent the budget, the browser's read is shed
   * with a 429, React Query KEEPS the empty answer, and nothing refetches — so
   * the table paints zero rows and a DOM wait of any length cannot succeed.
   * Observed on staging for 2.4.5 on `otel-span-type-override` and
   * `otel-dotted-metadata-key-filter`, both of which pass immediately on their
   * own; the same pathology, and the same remedy, as {@link waitForReady} and
   * `ThreadPanelPage.waitForFullyLoaded`.
   *
   * The reload is what makes it recoverable: every Logs filter chip writes its
   * filter into the URL (with `replaceIn`), so remounting from the current URL
   * re-issues the SAME filtered read rather than reading the cache that holds
   * the shed answer.
   *
   * This is not a loosened assertion, and deliberately so in two ways:
   *
   *  - it only reloads when the table is EMPTY, which is the shed-read
   *    signature. A table that settled on the wrong NON-ZERO count is a real
   *    disagreement between the filter and the seed, so that rethrows at once
   *    rather than being retried into a different answer.
   *  - the last attempt rethrows the locator's own failure, so a filter that
   *    genuinely matches nothing still fails, with the same message as before.
   *
   * Refuses `expected === 0`: for a caller whose claim IS an empty table, the
   * empty state is the expected answer and reloading past it would be the
   * loosening this avoids. Assert {@link noMatchingResults} instead.
   */
  async waitForSpanRowCount(
    expected: number,
    opts: { message?: string; attempts?: number; timeout?: number } = {},
  ): Promise<void> {
    if (!Number.isInteger(expected) || expected < 1) {
      throw new Error(
        `LogsPage.waitForSpanRowCount: expected must be a positive integer, got ${expected} — ` +
          'a spec asserting an EMPTY table wants noMatchingResults, not this',
      );
    }
    const attempts = opts.attempts ?? 3;
    return test.step(`Wait for the Spans table to settle on ${expected} row(s)`, async () => {
      for (let attempt = 1; attempt <= attempts; attempt++) {
        const isLast = attempt === attempts;
        try {
          await expect(this.spanRows, opts.message).toHaveCount(expected, {
            ...(opts.timeout ? { timeout: opts.timeout } : {}),
          });
          return;
        } catch (error) {
          if (isLast || (await this.spanRows.count()) !== 0) throw error;
          await this.page.reload();
          await this.waitForSpansReady({ timeout: 60_000 });
        }
      }
    });
  }

  /**
   * The ids rendered on the current page of the table, in table order.
   *
   * A span row's `data-row-id` is the span id, the same contract the traces
   * view uses for trace ids.
   */
  async readRowIdsOnPage(): Promise<string[]> {
    return test.step('Read the row ids on the current page', async () => {
      await this.traceRows.first().waitFor({ state: 'visible' });
      const ids = await this.traceRows.evaluateAll((rows) =>
        rows.map((row) => row.getAttribute('data-row-id') ?? ''),
      );
      if (ids.some((id) => id === '')) {
        throw new Error('LogsPage.readRowIdsOnPage: a rendered row carried no data-row-id');
      }
      return ids;
    });
  }

  /** The pagination footer's "Showing 1-25 of 130" label. */
  private get paginationSummary(): Locator {
    return this.page.getByText(/^Showing [\d,]+-[\d,]+ of [\d,]+$/);
  }

  /**
   * The population the table's footer reports, or `null` while it reports none.
   *
   * `DataTablePagination` renders nothing at all when `total` is 0, so an
   * absent footer is not a missing element — it is the table saying it has no
   * rows, which is also what a caller sees while the list request is still in
   * flight. Returned rather than waited on, so a caller polls for the number it
   * expects instead of racing the fetch and reading whichever view answered
   * first.
   */
  async readPaginationTotal(): Promise<number | null> {
    return test.step('Read the population the table footer reports', async () => {
      const summary = this.paginationSummary;
      if ((await summary.count()) === 0) return null;
      const text = ((await summary.textContent()) ?? '').trim();
      const match = /of ([\d,]+)$/.exec(text);
      return match ? Number(match[1].replace(/,/g, '')) : null;
    });
  }

  /**
   * The pagination footer's "Showing 1-25 of 130", parsed.
   *
   * `total` is what the table tells the user the population is, and it comes
   * from the listing's own envelope rather than from the rows on screen — so a
   * read that lost rows shows up here as a `total` the collected ids cannot
   * account for. Rendered with `toLocaleString()`, hence the comma strip.
   */
  async readPaginationSummary(): Promise<{ from: number; to: number; total: number }> {
    return test.step('Read the table pagination summary', async () => {
      const summary = this.paginationSummary;
      await summary.waitFor({ state: 'visible' });
      const text = ((await summary.textContent()) ?? '').trim();
      const match = /^Showing ([\d,]+)-([\d,]+) of ([\d,]+)$/.exec(text);
      if (!match) {
        throw new Error(`LogsPage.readPaginationSummary: could not parse "${text}"`);
      }
      const toNumber = (value: string) => Number(value.replace(/,/g, ''));
      return {
        from: toNumber(match[1]),
        to: toNumber(match[2]),
        total: toNumber(match[3]),
      };
    });
  }

  /**
   * The shared pagination control's "next page" button.
   *
   * The four nav buttons in `DataTablePagination` are icon-only: no text, no
   * accessible name, no `data-testid`, and identical class lists — so the icon
   * is the only thing that tells them apart. They are addressed here by the
   * lucide class the icon carries (`lucide-chevron-right`), scoped to the
   * element holding the "Showing …" label so a chevron elsewhere on the page
   * cannot match. **A `data-testid` belongs on these buttons**; it is not added
   * in this change because these specs are verified against a deployed
   * environment, which a front-end change in the same PR would not reach — so
   * the spec could not be run before review.
   */
  private get nextPageButton(): Locator {
    return this.paginationSummary
      .locator('xpath=..')
      .locator('button:has(svg.lucide-chevron-right)');
  }

  /**
   * Advance the table one page, and wait until the rows on screen are actually
   * the next page's.
   *
   * Both conditions are needed, and the second is the one that matters. The
   * footer's "Showing 51-100" is derived from the page counter, so it flips the
   * instant the click lands — while the table keeps rendering the previous
   * page's rows until the new fetch resolves (`isPlaceholderData`, which is
   * also what the loading overlay is driven from). Waiting on the footer alone
   * reads the page you just left, so a caller collecting ids across pages
   * counts it twice and never sees the page it missed. Observed as a ~1-in-4
   * flake before this gate was added.
   *
   * The first row's id is the discriminator: two pages of a uniform table look
   * alike, but no id appears on both.
   */
  async goToNextPage(): Promise<void> {
    return test.step('Advance to the next page of the table', async () => {
      const from = (await this.readPaginationSummary()).from;
      const firstRowId = await this.traceRows.first().getAttribute('data-row-id');
      const button = this.nextPageButton;
      await expect(button, 'exactly one next-page control').toHaveCount(1);
      await button.click();

      await expect
        .poll(
          async () => {
            const summary = await this.readPaginationSummary();
            const firstRowNow = await this.traceRows.first().getAttribute('data-row-id');
            return summary.from > from && firstRowNow !== firstRowId;
          },
          { timeout: 30_000 },
        )
        .toBe(true);
    });
  }

  /**
   * The value a metrics card renders, e.g. "0.5s" for Avg duration.
   *
   * `type` is the KPI metric key the card is keyed on — `count`, `errors`,
   * `avg_duration`, `total_cost` (see MetricsSummary).
   */
  metricsCardValue(type: string): Locator {
    return this.page.getByTestId(`metrics-card-${type}-value`);
  }

  /**
   * The period-over-period delta a metrics card renders next to its value,
   * e.g. "125%" or "25pp". Returns the bare magnitude+unit; the arrow direction
   * is an icon, not text.
   *
   * The delta carries no test id of its own, but it is not merely "the card's
   * trailing text" either: `MetricCard` renders it as the span immediately
   * after the value span, both inside the same flex row, so it is addressed
   * structurally. Subtracting the value's text from the card's instead would
   * mis-parse whenever the value's characters also occur in the delta — a card
   * reading `0` beside a `-100%` delta finds the `0` in `100` and returns
   * `"%"`. The current seed happens to avoid that; the next one need not.
   *
   * Only rendered when each card is at least 240px wide (`getCardMode`), so a
   * caller asserting on it must widen the viewport. `renderChange()` also
   * returns nothing at all when the delta is undefined or non-finite, which is
   * why an absent sibling is reported as such rather than read as "".
   */
  async readMetricsCardDelta(type: string): Promise<string> {
    return test.step(`Read the "${type}" metrics card delta`, async () => {
      const value = this.metricsCardValue(type);
      await value.waitFor({ state: 'visible' });
      const delta = value.locator('xpath=following-sibling::span[1]');
      if ((await delta.count()) === 0) {
        throw new Error(
          `LogsPage.readMetricsCardDelta: card "${type}" rendered no delta beside its ` +
            `value — the viewport may be too narrow (needs ~240px per card), or the ` +
            `delta is undefined/non-finite`,
        );
      }
      return ((await delta.innerText()) ?? '').replace(/\s+/g, ' ').trim();
    });
  }

  /**
   * Open Logs with the Threads tab active for the given project.
   *
   * `timeRange` is the page's own `time_range` query param, the same one
   * `gotoSpans` takes. Two reasons a spec states it rather than inheriting the
   * default: the value is also persisted in localStorage and the URL is what
   * outranks it, so an unstated range is whatever the profile last stored; and
   * it decides whether the read is windowed at all — `alltime` sends no
   * `from_time`, and only a windowed read takes the `trace_threads` inner-join
   * branch. A spec about that branch has to say which range it means.
   *
   * Note that `alltime` is NOT available here: `ThreadsTab` passes
   * `excludePresets: [DATE_RANGE_PRESET_ALLTIME]`, so the Threads read is always
   * windowed and a caller asking for it gets the default preset instead. A
   * threads spec therefore states a bounded preset (`past24hours`, …) and seeds
   * inside it, rather than reaching for the unwindowed read its Traces sibling
   * can use.
   *
   * `size` is the table's page size, stated for the same reason `gotoTraces`
   * states it: the value is persisted in localStorage as well as carried in the
   * URL, so a spec that wants its whole seed on one page has to say how big a
   * page is.
   */
  async gotoThreads(
    projectId: string,
    opts: {
      timeRange?: string;
      size?: number;
      /**
       * The shared `environment` param, stated in the URL rather than picked
       * from the dropdown.
       *
       * Two things need this. The param outranks the per-project localStorage
       * memory `useLogsEnvironment` keeps, so a spec that wants a known
       * starting point has to say so; and an inbound name the workspace does
       * not know is a branch reachable no other way — the dropdown can only
       * offer names that exist.
       */
      environment?: string;
      /** The Threads table's own `threads_page`, for asserting a reset to 1. */
      threadsPage?: number;
    } = {},
  ): Promise<void> {
    return test.step(
      `Open Logs (Threads) for project ${projectId}${opts.timeRange ? ` over ${opts.timeRange}` : ''}${opts.environment ? ` in environment ${opts.environment}` : ''}`,
      async () => {
        this.projectId = projectId;
        const env = loadEnvConfig();
        const params = new URLSearchParams({ logsType: 'threads' });
        if (opts.timeRange !== undefined) params.set('time_range', opts.timeRange);
        if (opts.size !== undefined) params.set('size', String(opts.size));
        if (opts.environment !== undefined) params.set('environment', opts.environment);
        if (opts.threadsPage !== undefined) params.set('threads_page', String(opts.threadsPage));
        await this.page.goto(
          `${env.baseUrl}/${env.workspace}/projects/${projectId}/logs?${params}`,
        );
      },
    );
  }

  /**
   * Wait until the Logs table has either a row or its empty state on screen.
   *
   * `timeout` is opt-in and defaults to the config's 15s `actionTimeout`, which
   * is what every existing caller gets. A caller whose project is large or
   * freshly seeded should raise it: the first row cannot paint until the listing
   * AND its count query have both answered over a project the write path is
   * still catching up with, and on a shared cloud workspace that has been
   * observed to take longer than 15s for a ~25-row project — surfacing as a
   * flake in `waitForReady` rather than in whatever the spec went on to assert.
   *
   * Not simply raised for everyone: a longer default would also lengthen the
   * failure of every spec whose project legitimately has no rows, turning a
   * quick, clear failure into a slow one.
   *
   * Reloads (at most twice) when the table settled on "No matching results"
   * because its list read was shed — see {@link waitForTraceRow} for why the
   * frontend never recovers from that on its own. Gated on the shed read, not
   * on the empty table: a list that answered 200 with no rows gets no reload
   * and still fails here exactly as it always did.
   */
  async waitForReady(opts: { timeout?: number } = {}): Promise<void> {
    return test.step('Wait for Logs table ready', async () => {
      const realRow = this.page.locator('tr[data-row-id]').first();
      const emptyState = this.page.getByText('No traces yet');
      for (let reloads = 0; reloads < 2; reloads++) {
        await realRow
          .or(emptyState)
          .or(this.noMatchingResults)
          .first()
          .waitFor({ state: 'visible', ...(opts.timeout ? { timeout: opts.timeout } : {}) });
        if (!(await this.noMatchingResults.isVisible()) || !(await this.listReadWasShed())) break;
        // Stood off first: on staging a reload issued straight away was shed
        // again, every time, inside the same rate-limit window.
        await this.page.waitForTimeout(reloads === 0 ? 5_000 : 15_000);
        await this.page.reload();
      }
      await Promise.race([
        realRow.waitFor({ state: 'visible', ...(opts.timeout ? { timeout: opts.timeout } : {}) }),
        emptyState.waitFor({
          state: 'visible',
          ...(opts.timeout ? { timeout: opts.timeout } : {}),
        }),
      ]);
      await this.page.waitForFunction(() => {
        const txt = document.body.innerText;
        return /Traces\s+\d+/i.test(txt);
      });
    });
  }

  /**
   * Whether a Logs list read (traces, spans or threads) issued since the page
   * last loaded was answered 429 or 5xx. Scoped to the current document so a
   * read shed before a reload cannot justify another one.
   */
  private async listReadWasShed(): Promise<boolean> {
    const requests = await this.page.requests();
    let loadedAt = -1;
    requests.forEach((r, i) => {
      if (r.isNavigationRequest() && r.frame() === this.page.mainFrame()) loadedAt = i;
    });
    for (const request of requests.slice(loadedAt + 1)) {
      if (request.method() !== 'GET') continue;
      if (!/\/v1\/private\/(traces|spans|traces\/threads)\/?$/.test(new URL(request.url()).pathname)) {
        continue;
      }
      const status = (await request.response())?.status() ?? 0;
      if (status === 429 || status >= 500) return true;
    }
    return false;
  }

  async countTraces(): Promise<number> {
    return test.step('Read trace count', async () => {
      // Prefer the value-only testid so we never accidentally parse the delta
      // (e.g. "+5.0%") that the card also renders.
      const valueEl = this.page.getByTestId('metrics-card-count-value');
      if (await valueEl.isVisible().catch(() => false)) {
        const text = (await valueEl.textContent()) ?? '';
        const digits = text.replace(/\D/g, '');
        if (digits) return Number(digits);
      }
      // Fallback for staging deploys that don't yet have the value-only testid:
      // pull the count out of the "Traces N" stat text in the body.
      const handle = await this.page.waitForFunction(() => {
        const txt = document.body.innerText;
        const m = txt.match(/Traces\s+(\d+)/i);
        return m ? Number(m[1]) : null;
      });
      return (await handle.jsonValue()) as number;
    });
  }

  async openTraceById(traceId: string): Promise<TracePanelPage> {
    return test.step(`Open trace ${traceId}`, async () => {
      if (!this.projectId) {
        throw new Error('LogsPage.openTraceById: call goto(projectId) first');
      }
      const env = loadEnvConfig();
      const url = `${env.baseUrl}/${env.workspace}/projects/${this.projectId}/logs?trace=${traceId}`;
      await this.page.goto(url);
      return new TracePanelPage(this.page, traceId);
    });
  }

  /**
   * Open the trace panel with one SPAN already selected, by URL.
   *
   * Distinct from `openTraceById` plus `TracePanelPage.selectSpan`, which
   * reaches the same state by clicking through the span tree. Two things need
   * the URL form:
   *
   *  - the span-selected toolbar renders differently from the trace-selected one
   *    (`dataToView` is the span), and a spec enumerating that difference over
   *    several spans wants each one reached from a clean document rather than
   *    from whatever the previous selection left behind;
   *  - `logsType` decides which table the panel is opened OVER, and it is
   *    persisted per project — so "the panel behaves the same on the Threads tab
   *    as on the Traces tab" is only expressible by stating the param.
   *
   * `projectId` is taken explicitly rather than from a previous `goto`, because
   * this is itself the first navigation in the specs that use it.
   */
  async openSpanById(
    projectId: string,
    traceId: string,
    spanId: string,
    opts: { logsType?: 'traces' | 'threads' } = {},
  ): Promise<TracePanelPage> {
    return test.step(
      `Open span ${spanId} of trace ${traceId} over the ${opts.logsType ?? 'traces'} tab`,
      async () => {
        this.projectId = projectId;
        const env = loadEnvConfig();
        const params = new URLSearchParams({
          logsType: opts.logsType ?? 'traces',
          trace: traceId,
          span: spanId,
        });
        await this.page.goto(
          `${env.baseUrl}/${env.workspace}/projects/${projectId}/logs?${params}`,
        );
        return new TracePanelPage(this.page, traceId);
      },
    );
  }

  /**
   * Open a trace by clicking its row, the way a user reaches one.
   *
   * Distinct from {@link openTraceById}, which navigates to the trace's URL and
   * so reloads the page: a spec about what the panel remembers between openings
   * needs the in-app path, because a reload resets everything for free and
   * would make the assertion pass without the panel doing anything.
   */
  async openTraceByRow(traceId: string): Promise<TracePanelPage> {
    return test.step(`Open trace ${traceId} from its row`, async () => {
      const row = this.traceRow(traceId);
      await expect(row, 'exactly one row for this trace').toHaveCount(1);
      await row.click();
      const panel = new TracePanelPage(this.page, traceId);
      await panel.waitForFullyLoaded();
      return panel;
    });
  }

  /**
   * Follow a URL the BACKEND chose — the `Location` of a
   * `/v1/session/redirect/*` answer — and return the trace panel it should have
   * opened.
   *
   * Distinct from {@link openTraceById}, and it has to be: that method BUILDS
   * the URL from `env.baseUrl`, the workspace and `/logs?trace=`, so a spec
   * about whether the backend's own URL lands would be asserting against a URL
   * this suite wrote. Here the string is an argument and nothing reconstructs
   * it — which is the only way "the link the SDK printed works" is expressible.
   *
   * `projectId` is adopted from the landed URL rather than taken as an
   * argument, for the same reason: the project in the link is part of what is
   * under test, so a caller that passed it in could not notice the link naming
   * the wrong one. It is read back out of the path so later POM calls on this
   * instance (`traceRow`, `openTraceById`) work as they would after a `goto`.
   */
  async landOnTraceLink(location: string, traceId: string): Promise<TracePanelPage> {
    return test.step(`Follow the backend's trace link to ${traceId}`, async () => {
      await this.page.goto(location);
      const landedProjectId = new URL(this.page.url()).pathname.match(
        /\/projects\/([^/]+)\//,
      )?.[1];
      // Asserted rather than left undefined: `projectId` being null is what
      // every other method on this POM throws on, and a landing that produced
      // no project segment at all is a finding in its own right — not a reason
      // for a later call to report "call goto(projectId) first".
      expect(
        landedProjectId,
        'the landed URL names a project in its path',
      ).toBeDefined();
      this.projectId = landedProjectId!;
      return new TracePanelPage(this.page, traceId);
    });
  }

  async openFirstTrace(): Promise<TracePanelPage> {
    return test.step('Open first trace in table', async () => {
      const row = this.traceRows.first();
      await row.waitFor({ state: 'visible' });
      const traceId = await row.getAttribute('data-row-id');
      if (!traceId) {
        throw new Error('LogsPage.openFirstTrace: first row has no data-row-id attribute');
      }
      await row.click();
      return new TracePanelPage(this.page, traceId);
    });
  }

  async readTraceIdsInOrder(): Promise<string[]> {
    return test.step('Read trace IDs in table order', async () => {
      await this.traceRows.first().waitFor({ state: 'visible' });
      const rows = await this.traceRows.all();
      const ids: string[] = [];
      for (const row of rows) {
        const id = await row.getAttribute('data-row-id');
        if (id) ids.push(id);
      }
      return ids;
    });
  }

  /**
   * The current project's item in the breadcrumb, shown when navigated to /logs.
   * Matched by text rather than role: older UIs render it as a link, newer ones
   * (project menu redesign) as a dropdown button — the name is present in both.
   */
  breadcrumbProjectLink(projectName: string): Locator {
    return this.page
      .getByRole('navigation', { name: 'breadcrumb' })
      .getByText(projectName, { exact: true });
  }

  get traceRows(): Locator {
    return this.page.locator('tr[data-row-id]');
  }

  /**
   * A trace row, keyed by trace id. `data-row-id` is set from the row model by
   * the shared DataTable, so it is a first-class hook rather than a structural
   * fallback — the same one datasets/dataset-items/compare-experiments key on.
   * There is no text-based alternative: the id is a filter field, not a rendered
   * column, so it appears nowhere in the row's visible cells.
   */
  traceRow(traceId: string): Locator {
    return this.page.locator(`tr[data-row-id="${traceId}"]`);
  }

  /**
   * Wait for a trace's own row to be in the table, re-issuing the listing if
   * the table came back without it.
   *
   * The table is filled by `GET /v1/private/traces/`, which is rate limited per
   * workspace. When parallel specs have spent the budget that call is shed with
   * a 429, the empty answer is kept, and nothing refetches — so the table stays
   * rowless and a wait on `data-row-id` can never succeed however long it runs.
   * Observed on staging for 2.2.136 on the `page.goBack()` return from a trace
   * panel, with the trace reading back fine through the backend client (which
   * carries `withRateLimitRetry` for exactly this burst; the browser has none).
   *
   * Not a loosened assertion: the row must still resolve to exactly one
   * element, and the last attempt rethrows the locator's own failure — so a
   * trace the table genuinely never lists still fails here, naming that trace,
   * rather than being reported as a rate limit.
   */
  async waitForTraceRow(
    traceId: string,
    opts: { attempts?: number; timeout?: number } = {},
  ): Promise<void> {
    const attempts = opts.attempts ?? 3;
    const timeout = opts.timeout ?? 20_000;
    return test.step(`Wait for the row of trace ${traceId}`, async () => {
      for (let attempt = 1; attempt <= attempts; attempt++) {
        const isLast = attempt === attempts;
        try {
          await expect(
            this.traceRow(traceId),
            'exactly one row for this trace',
          ).toHaveCount(1, { timeout: isLast ? timeout + 10_000 : timeout });
          return;
        } catch (error) {
          if (isLast) throw error;
          await this.page.reload();
          await this.waitForReady({ timeout: 60_000 });
        }
      }
    });
  }

  /** Tick the selection checkbox on a trace's row. */
  async selectTrace(traceId: string): Promise<void> {
    return test.step(`Select trace ${traceId}`, async () => {
      await this.traceRow(traceId).getByRole('checkbox', { name: 'Select row' }).click();
    });
  }

  /**
   * Open the "Add to" dropdown in the traces actions panel and pick "Dataset".
   *
   * The dropdown offers Test suite / Dataset / Annotation queue from one
   * trigger (`AddToDropdown`), so the menu item is matched exactly — "Dataset"
   * as a substring would also match nothing else today, but the list is the
   * kind that grows. Callers select rows first via `selectTrace()`; the
   * trigger is disabled until at least one is ticked.
   */
  async openAddToDataset(): Promise<AddToDatasetDialogPage> {
    return test.step('Open Add to → Dataset', async () => {
      await this.page.getByRole('button', { name: 'Add to' }).click();
      await this.page.getByRole('menuitem', { name: 'Dataset', exact: true }).click();
      const dialog = new AddToDatasetDialogPage(this.page);
      await expect(dialog.root, 'the Add to dataset dialog is open').toBeVisible();
      return dialog;
    });
  }

  /**
   * The same dropdown's "Test suite" entry.
   *
   * Exact, for the reason `openAddToDataset` gives: the three entries come from
   * one `AddToDropdown`, and the list is the kind that grows. Callers select
   * rows first — the trigger is disabled until at least one is ticked.
   */
  async openAddToTestSuite(): Promise<AddToTestSuiteDialogPage> {
    return test.step('Open Add to → Test suite', async () => {
      await this.page.getByRole('button', { name: 'Add to' }).click();
      await this.page.getByRole('menuitem', { name: 'Test suite', exact: true }).click();
      const dialog = new AddToTestSuiteDialogPage(this.page);
      await expect(dialog.root, 'the Add to test suite dialog is open').toBeVisible();
      return dialog;
    });
  }

  /**
   * The bulk-delete (trash) button in the traces actions panel. It renders as an
   * icon-only button with no accessible name — the "Delete" label lives in a
   * hover tooltip portal — so the testid is the only stable handle.
   */
  get bulkDeleteButton(): Locator {
    return this.page.getByTestId('traces-bulk-delete-button');
  }

  /** The "Delete traces" confirmation dialog. */
  get deleteTracesDialog(): Locator {
    return this.page.getByRole('dialog').filter({ hasText: 'Delete traces' });
  }

  /**
   * Bulk-delete the currently selected traces: open the confirm dialog and
   * accept it. Callers select rows first via selectTrace().
   */
  async bulkDeleteSelected(): Promise<void> {
    return test.step('Bulk-delete selected traces', async () => {
      await this.bulkDeleteButton.click();
      const dialog = this.deleteTracesDialog;
      await dialog.waitFor({ state: 'visible' });
      await dialog.getByRole('button', { name: 'Delete traces' }).click();
      await dialog.waitFor({ state: 'hidden' });
    });
  }

  /**
   * The "Selected: N" label in the selection action bar, which only renders
   * while at least one row is ticked.
   *
   * Matched on text because the bar exposes no testid and no role of its own —
   * it is a plain `<span>` inside a sticky container. The count is part of the
   * match rather than something read back out of it, so asserting visibility
   * asserts the number too: a selection that reached four rows renders
   * "Selected: 4" and this locator finds nothing.
   */
  selectionCount(count: number): Locator {
    return this.page.getByText(`Selected: ${count}`, { exact: true });
  }

  /**
   * The "Manage tags" button in the traces actions panel, which opens the
   * shared-tags dialog for the current selection.
   */
  get manageTagsButton(): Locator {
    return this.page.getByRole('button', { name: 'Manage tags' });
  }

  /** The "Manage shared tags" dialog. */
  get manageTagsDialog(): Locator {
    return this.page.getByRole('dialog').filter({ hasText: 'Manage shared tags' });
  }

  /**
   * Add one tag to every selected trace through the Manage shared tags dialog.
   *
   * `itemCount` is not a convenience: the confirm button is labelled
   * "Update tags for N items", so passing the number the caller believes it
   * selected makes the click itself an assertion that the dialog agrees. A
   * dialog that had picked up a different row set would render a different
   * label and this method would fail rather than quietly tag the wrong traces.
   *
   * The tag input is a bare `<input type="text">` that only mounts after the
   * "Add tag" chip is clicked, and it has neither a testid nor a label — the
   * textbox role inside the dialog is the most stable handle available. Enter
   * commits it: the dialog's own Enter handler is guarded on `!isAdding`, so
   * while the input is open it is the input that consumes the key.
   */
  async addSharedTagToSelection(tag: string, itemCount: number): Promise<void> {
    return test.step(`Add shared tag "${tag}" to ${itemCount} selected traces`, async () => {
      await this.manageTagsButton.click();
      const dialog = this.manageTagsDialog;
      await dialog.waitFor({ state: 'visible' });
      await dialog.getByTestId('add-tag-button').click();
      const input = dialog.getByRole('textbox');
      await input.waitFor({ state: 'visible' });
      await input.fill(tag);
      await input.press('Enter');
      const confirm = dialog.getByRole('button', {
        name: `Update tags for ${itemCount} ${itemCount === 1 ? 'item' : 'items'}`,
        exact: true,
      });
      await expect(confirm).toBeEnabled();
      await confirm.click();
      await dialog.waitFor({ state: 'hidden' });
    });
  }

  /**
   * The Duration cell of a trace row.
   *
   * Worth addressing directly because it is the one column that renders the
   * difference between a finished trace and one that was never closed: the FE's
   * `formatDuration` answers "NA" for a null duration, which is what a trace
   * submitted without an `end_time` shows while otherwise looking entirely
   * ordinary in the table.
   */
  durationCell(traceId: string): Locator {
    return this.page.locator(`[data-cell-id="${traceId}_duration"]`);
  }

  /**
   * One column header's TITLE, addressed by the label the user reads.
   *
   * The title and not the header cell, because the two are different click
   * targets with different handlers. `HeaderWrapper` puts the sort handler on
   * its own root, but when the table is showing column statistics it also
   * mounts a second row inside that root which calls `stopPropagation()` and
   * opens a percentile menu instead — and that menu then swallows the next
   * outside click. Clicking the header cell is therefore a coin toss between
   * sorting and opening a menu, decided by where the element's centre happens
   * to fall. The title span is inside the wrapper and outside the statistics
   * row, so a click on it always reaches the sort handler.
   *
   * By label rather than by column index: column order here is user-configurable
   * and persisted, so an `nth-child` would address whatever column the profile
   * happens to have put there.
   */
  private columnHeaderTitle(label: string): Locator {
    return this.page
      .getByRole('columnheader')
      .filter({ has: this.page.getByText(label, { exact: true }) })
      .getByText(label, { exact: true });
  }

  /**
   * Click a column header to advance its sort, and resolve once the URL says so.
   *
   * The settle point is the `<type>_sorting` param, not a row order: the table
   * re-requests on the new sort, so a caller reading rows the instant the click
   * returned would be as likely to read the PREVIOUS response. Waiting on the
   * param and then on the request is what makes the row order a real assertion.
   *
   * Returns the direction the URL ended up carrying, so a caller asserts the
   * direction it got rather than assuming the first click sorts descending.
   *
   * `'threads'` is here as well as the two entity tables because the Threads
   * tab mounts the same `DataTable` under its own `threads_sorting` param — but
   * its listing is `/v1/private/traces/threads`, a different endpoint from the
   * `/v1/private/traces` the Traces tab reads, so the request this waits on is
   * mapped from `type` rather than spelled from it. Note the Threads columns
   * take their sortability from the listing's own `sortable_by`, not from a
   * `sortable: true` on the column definition, so a header is only clickable
   * for a field `TraceThreadSortingFactory` lists.
   */
  async sortByColumn(
    type: 'traces' | 'spans' | 'threads',
    label: string,
    columnId: string,
  ): Promise<'asc' | 'desc'> {
    return test.step(`Sort the ${type} table by "${label}"`, async () => {
      const title = this.columnHeaderTitle(label);
      // Exactly one, not `.first()`: two columns rendering the same label would
      // otherwise sort whichever the DOM happened to order first.
      await expect(title, `exactly one "${label}" column header`).toHaveCount(1);

      const endpoint = type === 'threads' ? '/v1/private/traces/threads' : `/v1/private/${type}`;
      const listed = this.page.waitForResponse((response) => {
        // Trailing slash tolerated deliberately: the frontend's own
        // `TRACES_REST_ENDPOINT` / `SPANS_REST_ENDPOINT` are declared WITH one
        // (`/v1/private/traces/`), while the estate's backend client calls the
        // same endpoint without. Pinning either spelling makes this wait pass
        // or hang on which caller happened to issue the request.
        const pathname = new URL(response.url()).pathname.replace(/\/$/, '');
        return pathname.endsWith(endpoint) && response.ok();
      });
      await title.click();

      await expect
        .poll(async () => (await this.readUrlSorting(type))?.[0]?.id ?? null, {
          message: `${type}_sorting in the URL names the ${columnId} column`,
          timeout: 15_000,
        })
        .toBe(columnId);
      await listed;

      const sorting = await this.readUrlSorting(type);
      // Asserted away rather than defaulted: the poll above only proves the
      // param names the column, and a sort whose direction went missing is
      // exactly the sort that is not doing anything.
      expect(sorting, `${type}_sorting is in the URL`).not.toBeNull();
      expect(sorting!.length, `${type}_sorting carries exactly one clause`).toBe(1);
      return sorting![0].desc ? 'desc' : 'asc';
    });
  }

  /**
   * The sort clauses the URL carries for one table, parsed.
   *
   * `null` when the param is absent, which is deliberately distinct from `[]`:
   * "the table was never sorted" and "the sort was cleared" are different
   * states, and the first is the precondition that makes a first click mean
   * something.
   *
   * The URL carries TanStack's `{id, desc}` shape, which is NOT the
   * `{field, direction}` the API takes — `listLogsPage` spells that one. A spec
   * asserting both is asserting the table and the API agree.
   */
  async readUrlSorting(
    type: 'traces' | 'spans' | 'threads',
  ): Promise<Array<{ id: string; desc: boolean }> | null> {
    const raw = new URL(this.page.url()).searchParams.get(`${type}_sorting`);
    if (raw === null) return null;
    return JSON.parse(raw) as Array<{ id: string; desc: boolean }>;
  }

  /**
   * A trace row's cell for ONE named feedback score.
   *
   * Each score in the project is its own dynamic column, and every score the
   * project has ever carried is auto-selected into the table on a fresh profile
   * (`useDynamicColumnsCache`), so a seeded score needs no column configuration
   * to be visible.
   *
   * The column is declared with `id: 'feedback_scores.<name>'`, which
   * `mapColumnDataFields` hands to TanStack as an `accessorKey` and no explicit
   * id — and TanStack derives the id from an accessorKey by replacing the first
   * `.` with `_`. Hence `feedback_scores_<name>` here while the wire-level
   * `sorting`/`filters` params still take the dotted form. Same idiom as
   * `CompareExperimentsPage.readItemScore`.
   */
  feedbackScoreCell(traceId: string, scoreName: string): Locator {
    return this.page.locator(`td[data-cell-id="${traceId}_feedback_scores_${scoreName}"]`);
  }

  /**
   * A feedback-score cell's text AS RENDERED, and its height.
   *
   * `innerText`, never `textContent`, and that is the whole point of this
   * helper: the reason is seeded with a real `\n`, so a `textContent` read
   * reports the newline back from the DOM even on a build whose CSS collapsed it
   * on screen — and the spec would pass having verified nothing. `innerText` is
   * computed from the rendered box, so `white-space: normal` shows up in it as a
   * space.
   *
   * The height comes back with it because the two are one observation: at
   * Detailed row height the reason is written inline into the cell, so "the
   * newline survived" and "the cell grew to hold two lines" are the same claim
   * seen twice, and a caller that reads them in separate round-trips could have
   * them straddle a re-render.
   *
   * Counted before reading: a dynamic feedback-score column is named by the
   * score, so an ambiguous match would mean the table is rendering two columns
   * for one score — worth failing on rather than silently taking `.first()`.
   */
  async readFeedbackScoreCell(
    traceId: string,
    scoreName: string,
  ): Promise<{ text: string; height: number }> {
    return test.step(`read the rendered "${scoreName}" cell of trace ${traceId}`, async () => {
      const cell = this.feedbackScoreCell(traceId, scoreName);
      await expect(cell, `exactly one "${scoreName}" cell for trace ${traceId}`).toHaveCount(1);
      await expect(cell, `the "${scoreName}" cell for trace ${traceId}`).toBeVisible();
      return cell.evaluate((el) => ({
        text: (el as HTMLElement).innerText,
        height: el.getBoundingClientRect().height,
      }));
    });
  }

  /**
   * The hover trigger that holds a feedback score's reason at Compact/Medium
   * height — `FeedbackScoreReasonTooltip`'s `MessageSquareMore` icon.
   *
   * Addressed by the Lucide icon class because the trigger is a bare `div` with
   * no role, name or `data-testid`; the same idiom `CompareExperimentsPage` uses
   * for the shared table's icon-only controls, and for the same reason — these
   * specs run against a pre-built deployment, so a front-end attribute added
   * beside them would not exist in the build under test.
   *
   * Only ever used to tell the two render paths apart: its presence is what says
   * the cell took the tooltip branch rather than the inline one.
   */
  feedbackScoreReasonTooltipTrigger(traceId: string, scoreName: string): Locator {
    return this.feedbackScoreCell(traceId, scoreName).locator('svg.lucide-message-square-more');
  }

  /** The Errors/Duration/Estimated cost cell for a trace row, keyed by Ollie explain kind. */
  explainCell(traceId: string, kind: ExplainKind): Locator {
    return this.page.locator(`[data-cell-id="${traceId}_${EXPLAIN_COLUMN[kind]}"]`);
  }

  /**
   * The Estimated cost cell of a row — a trace, a span or a thread.
   *
   * The same cell {@link explainCell} addresses under the `cost` kind, named
   * for what it renders rather than for the Ollie affordance that happens to
   * live in it — a spec asserting the table's own cost column should not have
   * to ask for an "explain cell". Delegates rather than repeating the
   * `data-cell-id` so the column id stays declared once, in `EXPLAIN_COLUMN`.
   *
   * `rowId` is whatever the shared `DataTable` stamped as `data-row-id`, which
   * is the entity id of the row the active tab lists: the Traces and Threads
   * tabs render one cost column and so does the Spans tab, where the id is a
   * span's.
   */
  estimatedCostCell(rowId: string): Locator {
    return this.explainCell(rowId, 'cost');
  }

  /**
   * The Estimated cost cell of a SPAN row, in the Spans view.
   *
   * The same `data-cell-id` contract and the same `total_estimated_cost` column
   * id — `TracesSpansTab` declares the column once and lists it in
   * `DEFAULT_SPANS_COLUMNS` as well as `DEFAULT_TRACES_COLUMNS` — so this
   * delegates rather than repeating either. Named separately all the same,
   * because the two are different claims: the traces view's cell renders a
   * trace's ROLL-UP across its spans, and this one renders one span's own
   * resolved amount. A spec that means the second must not read as if it meant
   * the first.
   *
   * Row identity, not position: `spanRow` and this cell both key off the ids
   * the shared `DataTable` stamps, so a user-reordered column list cannot move
   * the assertion onto another cell.
   */
  spanEstimatedCostCell(spanId: string): Locator {
    return this.explainCell(spanId, 'cost');
  }

  /**
   * The Type cell of a SPAN row, in the Spans view.
   *
   * Spans-only by construction: `TracesSpansTab` adds the `type` column for
   * `TRACE_DATA_TYPE.spans` alone, and it is in `DEFAULT_SPANS_COLUMNS`, so it
   * is visible without the column picker being touched.
   *
   * `SpanTypeCell` renders `SPAN_TYPE_LABELS_MAP[value]` beside an icon — "LLM
   * call", "Tool", "Guardrail", "General" — and a bare `-` for a span with no
   * type at all. The label is what a user reads, which is why this is a cell
   * locator rather than a string helper: the caller asserts the label exactly,
   * and the dash case is an absence rather than a claim.
   *
   * Addressed by the table's own `data-cell-id` (`<rowId>_<columnId>`), like
   * every other cell on this page object: the spans table has no per-cell
   * testid, and column order is user-configurable and persisted, so position
   * is not stable.
   */
  spanTypeCell(spanId: string): Locator {
    return this.page.locator(`[data-cell-id="${spanId}_type"]`);
  }

  /**
   * Hover a trace's Errors/Duration/Estimated cost cell and click its Ollie
   * "Explain" owl trigger, opening the popover. The trigger only renders once
   * the Ollie assistant bridge handshake (mounted via the page's assistant
   * sidebar) completes, which can lag a beat after the table itself is
   * interactive — so this polls hover+lookup rather than asserting once.
   */
  async openExplain(traceId: string, kind: ExplainKind, timeoutMs = 60_000): Promise<void> {
    return test.step(`open Ollie explain (${kind}) for trace ${traceId}`, async () => {
      const cell = this.explainCell(traceId, kind);
      const button = cell.getByRole('button', { name: EXPLAIN_LABEL[kind] });
      await expect
        .poll(
          async () => {
            await cell.hover();
            return button.count();
          },
          { timeout: timeoutMs, intervals: [500, 1000, 2000] },
        )
        .toBeGreaterThan(0);
      await button.click();
    });
  }

  /**
   * Wait for the open Ollie explain popover to settle (loading -> done/error)
   * and return its rendered text. Scoped to the last `[role="status"]` live
   * region on the page — Radix unmounts a closed popover's content, so only
   * the currently-open one's region should be present.
   */
  async readExplanation(timeoutMs = 60_000): Promise<string> {
    return test.step('wait for Ollie explain popover to settle', async () => {
      const status = this.page.locator('[role="status"]').last();
      await expect(status).toHaveAttribute('aria-busy', 'false', { timeout: timeoutMs });
      const text = ((await status.textContent()) ?? '').trim();
      if (!text) {
        throw new Error('Ollie explain popover settled but rendered no text');
      }
      return text;
    });
  }

  /** Close the open Ollie explain popover. */
  async closeExplain(): Promise<void> {
    return test.step('close Ollie explain popover', async () => {
      await this.page.keyboard.press('Escape');
    });
  }

  /**
   * The "Continue conversation" link in the currently open Ollie explain
   * popover. Only rendered once the popover has settled with text (see
   * ExplainPopover.tsx) — call after `readExplanation()`.
   */
  continueConversationButton(): Locator {
    return this.page.getByRole('button', { name: 'Continue conversation' });
  }

  /**
   * Click "Continue conversation" to hand the explain popover's question +
   * cached answer off to the Ollie sidebar chat. This closes the popover as
   * a side effect (see ExplainPopover's onContinue).
   */
  async continueConversation(): Promise<void> {
    return test.step('continue the Ollie explain conversation in the sidebar', async () => {
      await this.continueConversationButton().click();
    });
  }

  // --- Filter chips ---

  /**
   * A filter chip's trigger button, keyed by chip id (see TRACE_CHIP_ORDER in
   * TracesSpansTab.tsx). Keyed by testid rather than accessible name because an
   * applied chip rewrites its own label — "Tags" becomes "Tags: contains prod" —
   * so a name-based locator would stop matching the moment the filter lands.
   *
   * Chip ids are snake_case domain keys; the rendered testid is kebab-case (see
   * chipTestId in the FE), so callers pass the id and this maps it.
   */
  filterChip(chipId: string): Locator {
    return this.page.getByTestId(`filter-chip-${chipId.replace(/_/g, '-')}`);
  }

  /**
   * The open chip's popover. Keyed by testid, not by `role=dialog`: the Logs
   * page mounts other dialogs (the delete-traces confirmation among them), and
   * a bare role lookup would match those too — so the filter helpers would
   * Escape-dismiss an unrelated confirmation.
   *
   * Only one chip popover is mounted at a time, so this resolves the open one —
   * but it still says nothing about *which* chip owns it, so callers acting on
   * a specific chip gate on that chip's aria-expanded (see openFilterChip).
   */
  get filterChipPopover(): Locator {
    return this.page.getByTestId('filter-chip-popover');
  }

  /** The "Clear all (N)" button, rendered only while at least one filter is applied. */
  get clearAllFiltersButton(): Locator {
    return this.page.getByTestId('filter-chips-clear-all');
  }

  /**
   * Open a chip's popover, leaving *this* chip the open one.
   *
   * Readiness is gated on the requested chip's own aria-expanded, not on "some
   * dialog is visible": only one chip popover is mounted at a time, so a
   * generic dialog check would report success while a different chip owned it
   * and the caller would then fill that chip's row instead. When another chip
   * is open it is dismissed first — Radix ignores a click on a second trigger
   * while one popover holds the pointer.
   *
   * The click is retried because Radix keeps a pointer-blocking layer mounted
   * for a beat after a popover closes, which swallows the first click.
   */
  async openFilterChip(chipId: string): Promise<void> {
    return test.step(`Open the "${chipId}" filter chip`, async () => {
      const chip = this.filterChip(chipId);
      await chip.waitFor({ state: 'visible' });
      const isOpen = async () =>
        (await chip.getAttribute('aria-expanded').catch(() => null)) === 'true';

      await expect
        .poll(
          async () => {
            if (await isOpen()) return true;
            if (await this.filterChipPopover.isVisible().catch(() => false)) {
              await this.closeFilterChip();
            }
            await chip.click().catch(() => {});
            return isOpen();
          },
          { intervals: [100, 250, 500, 1000] },
        )
        .toBe(true);
    });
  }

  /**
   * Close the open chip popover and wait for it to detach, so the next click
   * isn't swallowed by the closing animation.
   *
   * Escape is pressed twice by design: the autocomplete cells handle the first
   * one themselves (it resets the draft and blurs the input) without letting it
   * reach the popover, so a single press leaves the popover open. The second
   * press — now that focus has left the input — dismisses the popover itself.
   *
   * Focus is dropped out of the popover before each press, rather than relying
   * on the previous press having moved it. Radix's `DismissableLayer` listens
   * for Escape on the document, so a press from anywhere dismisses the popover
   * — UNLESS a focused descendant stops it propagating, which the autocomplete
   * input does for exactly as long as it holds focus. "The first press frees
   * the input" holds while the popover is quiet, but a chip whose options are
   * still being fetched (the Trace feedback scores chip fetches its score names)
   * re-renders and can take focus back, and then every press in the loop is
   * eaten and the poll times out with the popover still open. Blurring is the
   * non-destructive way to break that: it cannot activate a control the way a
   * click somewhere neutral could, and it has no effect at all on a popover
   * that is about to be dismissed anyway.
   *
   * The budget is stated rather than inherited for the same reason: the
   * implicit `expect.timeout` is 10s, which is the whole of a slow chip's own
   * option fetch on a loaded staging workspace.
   */
  async closeFilterChip(): Promise<void> {
    return test.step('Close the open filter chip popover', async () => {
      const popover = this.filterChipPopover;
      await expect
        .poll(
          async () => {
            if (!(await popover.isVisible().catch(() => true))) return false;
            await this.page
              .evaluate(() => (document.activeElement as HTMLElement | null)?.blur())
              .catch(() => {});
            await this.page.keyboard.press('Escape');
            return popover.isVisible().catch(() => false);
          },
          {
            intervals: [100, 250, 500, 1000],
            timeout: 20_000,
            message:
              'the chip popover must detach — it is modal, so while it is up every later click ' +
              'on the table is swallowed',
          },
        )
        .toBe(false);
    });
  }

  /**
   * One row of the open chip's query builder. A chip can hold several rows
   * ("Add tag" appends one) and every row reuses the same cell testids, so the
   * row scope is what keeps `fill()` unambiguous under Playwright strict mode.
   * Defaults to the first row, which is the one a freshly-opened chip renders.
   */
  filterChipRow(index = 0): Locator {
    return this.filterChipPopover.getByRole('listitem').nth(index);
  }

  /**
   * Apply a single-value filter (tags, name, error type, ...): open the chip,
   * type the value, then close so the debounced change commits.
   */
  async applyFilter(chipId: string, value: string, rowIndex = 0): Promise<void> {
    return test.step(`Filter by ${chipId} = "${value}"`, async () => {
      await this.openFilterChip(chipId);
      await this.filterChipRow(rowIndex).getByTestId('filter-chip-value-input').fill(value);
      await this.closeFilterChip();
    });
  }

  /**
   * The filter chip bar itself, scoped through the All-filters manager that
   * lives in it.
   *
   * Structural only in its last hop and anchored on identity rather than
   * position: `filter-chip-manager-trigger` is the one element of the bar that
   * carries a testid, and `..` is the bar it sits in. A scope is needed at all
   * because {@link singleSelectFilterChip} has to select a chip by its
   * accessible NAME, and a page-wide lookup for a button called "Type" would
   * also match the column picker's entry of the same name.
   *
   * A `data-testid` on the bar would express this better and should be added
   * when the FE is next touched here.
   */
  private get filterChipBar(): Locator {
    return this.page.getByTestId('filter-chip-manager-trigger').locator('..');
  }

  /**
   * A SINGLE-SELECT chip's trigger, addressed by the label it renders.
   *
   * By role and not by testid, which is NOT a preference: of the five chip
   * kinds only `BooleanChip` and `QueryBuilderChip` pass
   * `chipTestId(definition.id)` down to `ChipShell`, so a single-select chip
   * (`type` on the Spans tab), a numeric one and a time one carry no
   * `data-testid` at all — `filterChip('type')` resolves to nothing however
   * pinned the chip is. Adding the attribute in the FE is the better fix and is
   * out of this suite's reach: the spec runs against a DEPLOYED build, which
   * would not have it.
   *
   * `ChipShell` renders a real `<button>` whose text is the label, plus
   * `": <summary>"` once a value is applied — so the name is matched as a
   * prefix rather than exactly, and the caller asserts the count.
   */
  singleSelectFilterChip(label: string): Locator {
    return this.filterChipBar.getByRole('button', {
      name: new RegExp(`^${label.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}(:|$)`),
    });
  }

  /**
   * Apply a SINGLE-SELECT chip's filter by picking one of its offered options
   * (Type on the Spans tab, and every other `kind: 'single-select'` chip).
   *
   * A different popover from the one {@link applyFilter} drives, and not a
   * cosmetic difference: `SingleSelectChipPopoverContent` renders its options
   * as `DropdownMenuItem`s with no query-builder row and no value input at all,
   * so `filter-chip-value-input` never exists and `applyFilter` would time out
   * on it. It is also a bare `DropdownMenuContent` rather than the shared
   * `FilterChipPopover`, so it carries no `filter-chip-popover` testid either —
   * hence the open menu is addressed by role.
   *
   * `label` is the chip's own label and `optionLabel` the label the option
   * RENDERS, not the stored value: the two differ wherever a label map is
   * involved — `llm` is offered as "LLM call" — and the label is what a user
   * picks.
   *
   * The click is retried, the way {@link openFilterChip} does it, because Radix
   * keeps a pointer-blocking layer mounted for a beat after any popover closes
   * and swallows the first click — but gated on the MENU rather than on the
   * chip's `aria-expanded`, for the reason given at the poll. Selecting then
   * dismisses the menu itself (the item's own `onSelect`), so this waits for
   * that rather than pressing Escape — an Escape here would race the
   * dismissal.
   */
  async applySingleSelectFilter(label: string, optionLabel: string): Promise<void> {
    return test.step(`Filter by ${label} = "${optionLabel}" (single-select)`, async () => {
      const chip = this.singleSelectFilterChip(label);
      await expect(
        chip,
        `exactly one "${label}" chip on the filter bar — single-select chips carry no testid, ` +
          'so this is a role lookup scoped to the bar',
      ).toHaveCount(1);

      // Readiness is gated on the MENU being up, not on the chip's own
      // `aria-expanded`. Radix marks everything outside an open menu
      // `aria-hidden`, and `getByRole` honours that — so the moment the menu
      // opens the trigger stops resolving, and a poll that read an attribute
      // off it would time out on a chip that had opened perfectly. The chip is
      // only re-queried while the menu is absent, which is exactly when it is
      // visible again.
      const menu = this.page.getByRole('menu');
      await expect
        .poll(
          async () => {
            if (await menu.isVisible().catch(() => false)) return true;
            await chip.click({ timeout: 5_000 }).catch(() => {});
            return menu.isVisible().catch(() => false);
          },
          { intervals: [100, 250, 500, 1000], message: `the "${label}" chip must open` },
        )
        .toBe(true);

      const option = menu.getByRole('menuitem', { name: optionLabel, exact: true });
      await expect(
        option,
        `exactly one "${optionLabel}" option in the "${label}" chip`,
      ).toHaveCount(1);
      await option.click();
      await expect(
        menu,
        'selecting a single-select option dismisses the menu; while it is up every later ' +
          'click on the table is swallowed',
      ).toBeHidden();
    });
  }

  /**
   * Apply a keyed filter (feedback scores, metadata): these render a key cell
   * plus a value cell, and the key must be set before the value counts as applied.
   */
  async applyKeyedFilter(
    chipId: string,
    key: string,
    value: string,
    rowIndex = 0,
  ): Promise<void> {
    return test.step(`Filter by ${chipId} "${key}" = "${value}"`, async () => {
      await this.openFilterChip(chipId);
      const row = this.filterChipRow(rowIndex);
      await row.getByTestId('filter-chip-key-input').fill(key);
      await row.getByTestId('filter-chip-value-input').fill(value);
      await this.closeFilterChip();
    });
  }

  /** Toggle a boolean chip (e.g. "With errors"), which applies on a single click. */
  async toggleBooleanFilter(chipId: string): Promise<void> {
    return test.step(`Toggle the "${chipId}" filter`, async () => {
      await this.filterChip(chipId).click();
    });
  }

  /** The "All filters" manager's trigger — shared by all three Logs tabs. */
  get filterManagerTrigger(): Locator {
    return this.page.getByTestId('filter-chip-manager-trigger');
  }

  /** The open "All filters" menu. */
  get filterManagerMenu(): Locator {
    return this.page.getByRole('menu');
  }

  /**
   * Pick a chip out of the "All filters" manager.
   *
   * What this does depends on the chip, and that is the point rather than an
   * inconvenience. `FilterManagerPopover.handleSelectUnpinned` pins the chip and
   * opens its popover for every kind, and for two kinds it ALSO applies a filter
   * on the spot (opik#8724):
   *
   *  - a `boolean` chip is applied as `{ applied: true }`;
   *  - a `query-builder` chip with no `key` whose default operator takes no
   *    value — `comments`, whose `defaultOperator` is `is_not_empty` — is
   *    applied as a complete one-row filter.
   *
   * Everything else (a value-taking default like Trace name's `contains`, a
   * keyed chip like Trace feedback scores) is pinned and opened with nothing
   * applied, which is why `applyKeyedFilter()` follows this call rather than
   * being replaced by it — and `openFilterChip()` tolerates the already-open
   * popover.
   *
   * Deliberately no settle on a filter landing: whether one did is the
   * assertion for the specs that care, so a wait here would decide it.
   */
  async pinFilterChip(menuItemLabel: string): Promise<void> {
    return test.step(`Pick "${menuItemLabel}" from the All filters manager`, async () => {
      await this.filterManagerTrigger.click();
      const menu = this.filterManagerMenu;
      await menu.waitFor({ state: 'visible' });
      await menu.getByText(menuItemLabel, { exact: true }).click();
    });
  }

  /** Clear every applied filter via the "Clear all (N)" button. */
  async clearAllFilters(): Promise<void> {
    return test.step('Clear all filters', async () => {
      await this.clearAllFiltersButton.click();
      await this.clearAllFiltersButton.waitFor({ state: 'hidden' });
    });
  }

  // --- Free-text search ("Search by anything") ---

  /**
   * The "Search by anything" box that sits as `FilterChipBar`'s prefix on the
   * Traces, Spans and Threads tabs.
   *
   * `data-testid="search-input"` comes from the shared `SearchInput`, so it is
   * the FE's own stability contract rather than a structural fallback. The
   * testid is generic (the component is shared), so every method below asserts
   * the lookup resolved to exactly ONE box: a popover that mounted a second
   * SearchInput of its own would otherwise be typed into silently.
   */
  get searchBox(): Locator {
    return this.page.getByTestId('search-input');
  }

  /**
   * Type `term` into the search box and wait for the page to have taken it.
   *
   * The settle is on the URL's own `<type>_search` param, which is the page's
   * single source of truth for the term and what the next list/stats request is
   * built from — `SearchInput` is a `DebounceInput` with a 300ms delay, so a
   * caller that read the table straight after typing would be reading the
   * pre-search answer. Waiting on the committed param instead of on a fixed
   * delay is what keeps that deterministic.
   *
   * Compared lower-cased because `TracesSpansTab` commits
   * `search.trim().toLowerCase()` — the term that reaches the API is the
   * folded one, and `ilike` makes that equivalent. Callers that want the API
   * and the UI to be asking the identical question should pass a term that is
   * already lower-case.
   *
   * `type` is `'threads'` as well as the two entity tables, because the Threads
   * tab mounts the same `SearchInput` under its own `threads_search` param. Note
   * that `ThreadsTab` passes the raw term to the STATS read and the trimmed,
   * folded one to the listing, so a caller asserting that the count card and the
   * rows agree must pass a term that is already trimmed and lower-case — the
   * two are otherwise asking different questions by construction.
   *
   * Does NOT wait for the rows: what the table then shows is the assertion, and
   * a POM that waited for a particular row count would be deciding the answer
   * before the spec got to.
   */
  async searchFor(
    term: string,
    type: 'traces' | 'spans' | 'threads' = 'traces',
  ): Promise<void> {
    return test.step(`Search the ${type} table for "${term}"`, async () => {
      await expect(this.searchBox, 'exactly one search box on the Logs page').toHaveCount(1);
      await this.searchBox.fill(term);
      const committed = term.trim().toLowerCase();
      await this.page.waitForURL(
        (url) => url.searchParams.get(`${type}_search`) === committed,
        { timeout: 15_000 },
      );
    });
  }

  /**
   * Clear the search box, and wait for the term to leave the URL.
   *
   * Through the box's own Clear button — the control a user reaches for, and
   * the one that also resets the page back to 1. The param is dropped entirely
   * rather than set empty, so the wait is on absence.
   */
  async clearSearch(type: 'traces' | 'spans' | 'threads' = 'traces'): Promise<void> {
    return test.step(`Clear the ${type} table's search`, async () => {
      await expect(this.searchBox, 'exactly one search box on the Logs page').toHaveCount(1);
      // The Clear button only renders while the box holds text, and it is an
      // icon-only `Button` with no name — addressed as the button inside the
      // search box's own wrapper, which is the only one there.
      const clear = this.searchBox.locator('xpath=..').getByRole('button');
      await expect(clear, 'exactly one clear button beside the search box').toHaveCount(1);
      await clear.click();
      await this.page.waitForURL(
        (url) => {
          const value = url.searchParams.get(`${type}_search`);
          return value === null || value === '';
        },
        { timeout: 15_000 },
      );
    });
  }

  // --- Environment filter (opik#9177) ---
  //
  // One `EnvironmentFilterSelect` shared by the Traces, Spans and Threads tabs,
  // backed by the `environment` query param and a per-project localStorage
  // memory. It feeds the listing, the statistics read and the export alike, and
  // the tab resets to page 1 when the inbound name is one the workspace does
  // not know.

  /**
   * The environment dropdown's trigger, identified by the label it currently
   * reads — the environment's own name, "Untagged", or "All environments".
   *
   * The control carries no testid, and the label IS its accessible name, so
   * the label is both the handle and a thing worth asserting: it is the only
   * place the page says which environment the table below is scoped to.
   *
   * Parameterised rather than matched by a pattern over the three
   * possibilities, deliberately: a selected environment's name is an arbitrary
   * `[A-Za-z0-9_-]+` string, and a regex loose enough to accept one also
   * matches the breadcrumb's workspace button and whatever else in the chrome
   * happens to be a single-word button. The caller always knows what it set.
   */
  environmentFilterTrigger(label: string): Locator {
    return this.page.getByRole('button', { name: label, exact: true });
  }

  /**
   * Open the environment dropdown — whose trigger currently reads
   * `currentLabel` — and pick `name`, resolving once the `environment` query
   * param carries it.
   *
   * Gated on the URL rather than on the trigger's new label: the param is what
   * the listing, the statistics read and a reload all key on, and the label
   * changes from local state the moment the item is selected — so a caller
   * that waited on the label could read the table before the refetch went out.
   *
   * `name` is an environment's own name. "All environments" and "Untagged" are
   * deliberately not expressible here: they map to an ABSENT param and to the
   * `__untagged__` sentinel respectively, so each needs its own wait, and
   * folding three different post-conditions behind one argument is how a helper
   * quietly stops waiting for the right thing.
   */
  async selectEnvironment(currentLabel: string, name: string): Promise<void> {
    return test.step(`Filter Logs by environment "${name}"`, async () => {
      const trigger = this.environmentFilterTrigger(currentLabel);
      await expect(
        trigger,
        `exactly one environment filter control reading "${currentLabel}"`,
      ).toHaveCount(1);
      await trigger.click();
      const item = this.page.getByRole('menuitem', { name, exact: true });
      await expect(item, `exactly one "${name}" item in the environment dropdown`).toHaveCount(1);
      await item.click();
      await this.page.waitForURL((url) => url.searchParams.get('environment') === name);
    });
  }

  /**
   * Clear the environment selection by picking "All environments", resolving
   * once the `environment` param is GONE.
   *
   * Its own method rather than an argument to {@link selectEnvironment}, for
   * the reason that method gives: "All environments" maps to an ABSENT param
   * rather than to a value, so the post-condition is a different wait, and
   * folding two post-conditions behind one argument is how a helper quietly
   * stops waiting for the right thing.
   *
   * Needed because the selection is sticky. It lives in a per-project
   * localStorage memory as well as in the URL, so re-navigating to the tab
   * restores it — clearing is the only way back to the unfiltered table, and a
   * spec that expected a fresh `goto` to do it would be asserting against
   * behaviour the page does not have.
   */
  async clearEnvironment(currentLabel: string): Promise<void> {
    return test.step('Clear the Logs environment filter', async () => {
      const trigger = this.environmentFilterTrigger(currentLabel);
      await expect(
        trigger,
        `exactly one environment filter control reading "${currentLabel}"`,
      ).toHaveCount(1);
      await trigger.click();
      const item = this.page.getByRole('menuitem', { name: 'All environments', exact: true });
      await expect(item, 'exactly one "All environments" item in the dropdown').toHaveCount(1);
      await item.click();
      await this.page.waitForURL((url) => url.searchParams.get('environment') === null);
    });
  }

  /**
   * Every environment name the dropdown OFFERS, read with it open and left
   * closed again.
   *
   * Separate from {@link selectEnvironment} because "the selector lists it" and
   * "filtering by it narrows the table" are two different failures: a value
   * that resolved on the backend but never reaches this list is a filter nobody
   * can reach from the UI at all, and a spec that only ever selected by name
   * would pass over it — `selectEnvironment` asserts the item it is about to
   * click exists, which says nothing about the one that does not.
   *
   * Returns the names only. "All environments" and "Untagged" are dropped:
   * they are the control's own two constants rather than registry entries, so a
   * caller comparing against the environments it registered would have to
   * subtract them every time. The list is workspace-scoped and shared, so a
   * caller asserts its own names are present (and the names it expects refused
   * are absent) rather than comparing the whole set — another run's environment
   * appearing here is not this spec's failure.
   *
   * Closed with Escape rather than by clicking the trigger again: the trigger's
   * accessible name is the label, which is exactly what a selection changes, so
   * re-finding it after the menu opened is the one handle that may have moved.
   */
  async readOfferedEnvironments(currentLabel: string): Promise<string[]> {
    return test.step('Read the environments the dropdown offers', async () => {
      const trigger = this.environmentFilterTrigger(currentLabel);
      await expect(
        trigger,
        `exactly one environment filter control reading "${currentLabel}"`,
      ).toHaveCount(1);
      await trigger.click();
      const items = this.page.getByRole('menuitem');
      await expect(
        items.first(),
        'the environment dropdown must render at least one item once open',
      ).toBeVisible();
      const names = (await items.allInnerTexts()).map((t) => t.trim()).filter((t) => t !== '');
      await this.page.keyboard.press('Escape');
      await expect(items.first(), 'the environment dropdown must close again').toBeHidden();
      return names.filter((n) => n !== 'All environments' && n !== 'Untagged');
    });
  }

  /**
   * The `environment` query param as the page currently has it, or null when it
   * carries none.
   *
   * Read rather than asserted so a caller can say what it expects: an absent
   * param is the right answer after an unknown name is dropped, and the wrong
   * one after a tab switch.
   */
  currentEnvironmentParam(): string | null {
    return new URL(this.page.url()).searchParams.get('environment');
  }

  /** The `threads_page` query param as a number, defaulting to the page's own 1. */
  currentThreadsPage(): number {
    const raw = new URL(this.page.url()).searchParams.get('threads_page');
    return raw === null ? 1 : Number(raw);
  }

  // --- Threads tab ---

  /** The Threads/Traces/Spans tab toggle for "Threads". */
  get threadsTab(): Locator {
    return this.page.getByRole('radio', { name: 'Threads' });
  }

  /**
   * Wait for the Threads table to be ready. When a threadId is given, wait for
   * that specific row — threads are eventually consistent, so gating on "any
   * row" can pass before the seeded thread has been aggregated into the list.
   */
  async waitForThreadsReady(
    threadId?: string,
    opts: { timeout?: number } = {},
  ): Promise<void> {
    return test.step('Wait for Threads table ready', async () => {
      const target = threadId
        ? this.threadRow(threadId)
        : this.page.locator('tr[data-row-id]').first();
      // `timeout` opt-in, defaulting to the config's 15s actionTimeout, for the
      // same reason `waitForReady` takes one — and more so here: a thread row is
      // materialised from the traces that share its id, so the Threads listing
      // trails the trace write by a further aggregation step.
      await target.waitFor({
        state: 'visible',
        ...(opts.timeout ? { timeout: opts.timeout } : {}),
      });
    });
  }

  /**
   * The number shown in the "Threads" metrics card. The Threads view reuses the
   * same count-card testid as the Traces view; with the tab active this is the
   * thread count.
   */
  async countThreads(): Promise<number> {
    return test.step('Read thread count', async () => {
      const valueEl = this.page.getByTestId('metrics-card-count-value');
      await valueEl.waitFor({ state: 'visible' });
      const text = (await valueEl.textContent()) ?? '';
      const digits = text.replace(/\D/g, '');
      return digits ? Number(digits) : 0;
    });
  }

  /** A thread row, keyed by thread id (the row's data-row-id IS the thread id). */
  threadRow(threadId: string): Locator {
    return this.page.locator(`tr[data-row-id="${threadId}"]`);
  }

  /**
   * Tick the selection checkbox on a thread's row.
   *
   * The threads sibling of {@link selectTrace}. Separate rather than shared
   * because the two tables key their rows on different things — a trace row's
   * `data-row-id` is a UUID the server minted, a thread row's is the
   * producer-chosen `thread_id` string — so a caller passing one where the
   * other was meant would silently select nothing.
   */
  async selectThread(threadId: string): Promise<void> {
    return test.step(`Select thread ${threadId}`, async () => {
      const row = this.threadRow(threadId);
      await expect(row, 'exactly one row for this thread').toHaveCount(1);
      await row.getByRole('checkbox', { name: 'Select row' }).click();
    });
  }

  /**
   * The bulk-delete (trash) button in the THREADS actions panel.
   *
   * Not {@link bulkDeleteButton}: that one is `traces-bulk-delete-button`, a
   * testid `TracesActionsPanel` carries and `ThreadsActionsPanel` does not.
   * The threads control is an icon-only `Button` with no accessible name (its
   * "Delete" label lives in a hover tooltip portal) and no testid, so the
   * rendered lucide class is the only handle — the same compromise, and the
   * same `svg.lucide-*` form, as the estate's other icon-only controls.
   *
   * Deliberately page-wide rather than scoped to the actions panel:
   * `SelectionActionBar` exposes no testid, no role and no accessible name of
   * its own, so any "scope" would be a structural walk up from the one child
   * that does. The panel is the only thing on the Logs page that renders a
   * trash icon, and it renders at all only while a row is ticked — so callers
   * assert `toHaveCount(1)` before clicking, which is what makes the
   * unambiguity a check rather than an assumption.
   */
  get threadsBulkDeleteButton(): Locator {
    return this.page.locator('button:has(svg.lucide-trash)');
  }

  /**
   * The "Delete threads" confirmation dialog of the threads actions panel.
   *
   * Addressed through its heading, exactly: the thread DETAILS panel's own
   * confirm dialog is titled "Delete thread", and a `hasText` filter for the
   * singular would also match the plural. The heading is `DialogTitle`, which
   * Radix renders as an `<h2>`.
   */
  get deleteThreadsDialog(): Locator {
    return this.page
      .getByRole('dialog')
      .filter({ has: this.page.getByRole('heading', { name: 'Delete threads', exact: true }) });
  }

  /**
   * The copy {@link deleteThreadsDialog} carries, pinned so a spec can assert
   * the warning a user reads before confirming an irreversible delete.
   *
   * It names the CASCADE ("will also remove all linked traces"), which is the
   * half of this action a user cannot see from the Threads table — the table
   * shows no trace at all — so the sentence is the only warning there is.
   */
  static readonly DELETE_THREADS_DIALOG_DESCRIPTION =
    'Deleting threads will also remove all linked traces and their data. ' +
    'This action cannot be undone. Are you sure you want to continue?';

  /**
   * Accept {@link deleteThreadsDialog}, answering with the HTTP status the
   * batch-delete call returned.
   *
   * The status is returned rather than swallowed because the endpoint behind
   * this button — `POST /v1/private/traces/threads/delete` — is the one
   * opik#10001 put a `TRACE_DELETE` permission on, and `ConfirmDialog`'s
   * confirm button is wrapped in a `DialogClose`: the dialog closes on the
   * click itself, before the mutation answers. So a 403 and a 204 look
   * identical in the browser, and reading the response is the only way a spec
   * can tell "the delete was refused" from "the delete worked".
   *
   * Callers open the dialog themselves — via {@link threadsBulkDeleteButton} —
   * so they can assert on it before confirming; a combined "select, open,
   * confirm" helper would hide the conditionally-mounted dialog, which is the
   * thing opik#9920 put at risk.
   */
  async confirmDeleteThreads(): Promise<number> {
    return test.step('Confirm the thread bulk delete', async () => {
      const dialog = this.deleteThreadsDialog;
      const deleted = this.page.waitForResponse(
        (res) =>
          new URL(res.url()).pathname.endsWith('/v1/private/traces/threads/delete') &&
          res.request().method() === 'POST',
      );
      await dialog.getByRole('button', { name: 'Delete threads', exact: true }).click();
      const status = (await deleted).status();
      await dialog.waitFor({ state: 'hidden' });
      return status;
    });
  }

  /**
   * Every rendered thread row.
   *
   * The same locator as {@link traceRows} — one shared `DataTable` stamps
   * `data-row-id` on whichever entity it is rendering — but named for the
   * Threads tab so a spec about threads does not read as though it were
   * asserting on traces. Which table is on screen is `activeLogsTab()`'s
   * business, and a threads spec asserts that first.
   */
  get threadRows(): Locator {
    return this.page.locator('tr[data-row-id]');
  }

  /**
   * The thread ids rendered on the current page, in table order.
   *
   * The Threads table's `data-row-id` is the THREAD id — a string the producer
   * chose, not a UUID — which is also the only place it appears in the row: the
   * id is not one of the rendered columns, so there is no text-based alternative.
   */
  async readThreadIdsOnPage(): Promise<string[]> {
    return test.step('Read the thread ids on the current page', async () => {
      await this.threadRows.first().waitFor({ state: 'visible' });
      const ids = await this.threadRows.evaluateAll((rows) =>
        rows.map((row) => row.getAttribute('data-row-id') ?? ''),
      );
      if (ids.some((id) => id === '')) {
        throw new Error('LogsPage.readThreadIdsOnPage: a rendered row carried no data-row-id');
      }
      return ids;
    });
  }

  /**
   * Read the "Message count" cell for a thread. Note: the Threads view counts
   * messages, so a conversation of N turns (N traces) reports 2*N messages
   * (each trace contributes an input and an output message).
   */
  async readThreadMessageCount(threadId: string): Promise<number> {
    return test.step(`Read message count for thread ${threadId}`, async () => {
      const cell = this.threadRow(threadId).locator(
        `[data-cell-id="${threadId}_number_of_messages"]`,
      );
      await cell.waitFor({ state: 'visible' });
      const text = (await cell.textContent()) ?? '';
      const digits = text.replace(/\D/g, '');
      return digits ? Number(digits) : 0;
    });
  }

  /** The "First message" cell text for a thread. */
  threadFirstMessageCell(threadId: string): Locator {
    return this.threadRow(threadId).locator(`[data-cell-id="${threadId}_first_message"]`);
  }

  /** The "Last message" cell text for a thread. */
  threadLastMessageCell(threadId: string): Locator {
    return this.threadRow(threadId).locator(`[data-cell-id="${threadId}_last_message"]`);
  }

  /**
   * The "Total tokens" cell of a thread row — the `usage.total_tokens` column.
   *
   * Note the UNDERSCORE: `ThreadsTab` declares the column as
   * `usage.total_tokens`, `convertColumnDataToColumn` passes that through as the
   * `accessorKey` with no explicit `id`, and TanStack then derives the column id
   * from the accessor key with every `.` replaced by `_` — so the
   * `data-cell-id` the DataTable stamps is `<rowId>_usage_total_tokens`, not the
   * dotted form the column data uses. Both this column and Estimated cost are
   * in `DEFAULT_SELECTED_COLUMNS`, so a spec reaching for them does not have to
   * open the column picker first.
   */
  threadTotalTokensCell(threadId: string): Locator {
    return this.threadRow(threadId).locator(`[data-cell-id="${threadId}_usage_total_tokens"]`);
  }

  /**
   * Read the "Total tokens" cell of a thread row as a number.
   *
   * Throws rather than returning 0 when the cell renders the `-` placeholder
   * `ThreadsTab`'s `accessorFn` falls back to: an absent aggregate and a zero
   * one are different answers, and a reader that folded them together would let
   * a row with no usage at all pass an assertion about its token total.
   */
  async readThreadTotalTokens(threadId: string): Promise<number> {
    return test.step(`Read total tokens for thread ${threadId}`, async () => {
      const cell = this.threadTotalTokensCell(threadId);
      await cell.waitFor({ state: 'visible' });
      const text = ((await cell.textContent()) ?? '').trim();
      const digits = text.replace(/[^\d]/g, '');
      if (digits === '') {
        throw new Error(
          `LogsPage.readThreadTotalTokens: thread ${threadId} renders no token total ` +
            `(cell reads "${text}")`,
        );
      }
      return Number(digits);
    });
  }

  /**
   * The table's "No matching results" state — what the Logs tables render when
   * a search or a filter matched nothing.
   *
   * Addressed as the heading rather than by text: `DataTableNoMatchingData`
   * renders the same string as its illustration's `alt` too, so a role-less
   * lookup would be ambiguous about which element it found. Note this is also
   * what the table shows for a FAILED request, so a spec asserting it should
   * have checked the API's own answer for the same question first.
   */
  get noMatchingResults(): Locator {
    return this.page.getByRole('heading', { name: 'No matching results' });
  }

  /**
   * The table's ONBOARDING empty state — "No traces yet" / "No spans yet" —
   * which is a different claim from {@link noMatchingResults}.
   *
   * `TracesSpansTab` picks between the two from the spans/traces existence
   * probe alone (`showEmptyState = !isTableLoading && !hasProjectData &&
   * rows.length === 0 && page === 1`). So this panel means "this project has
   * never been logged to" and `noMatchingResults` means "it has, and this read
   * matched nothing" — telling a user the first when the second is true reads
   * as data loss. A spec about that distinction has to be able to name each
   * state separately, which is why this exists alongside the other rather than
   * as one "the table is empty" helper.
   *
   * Addressed as the heading for the same reason `noMatchingResults` is:
   * `DataTableEmptyContent` renders a `<h3>` title beside an `<img>` whose
   * `alt` is its own string, so the role lookup is the unambiguous one. Named
   * after the tab rather than hard-coded, because the title is built as
   * `No ${type} yet` from the active `TRACE_DATA_TYPE`.
   */
  onboardingEmptyState(type: LogsFilterScope): Locator {
    return this.page.getByRole('heading', { name: `No ${type} yet`, exact: true });
  }

  /**
   * The Quickstart CTA inside the onboarding empty state.
   *
   * The second half of "this is the onboarding panel": the heading alone is a
   * string, while this is the panel's own action (`openQuickstart`) and renders
   * nowhere else on the page. Asserted together with the heading so a build
   * that kept the words and lost the panel — or that rendered the words in some
   * other component — cannot satisfy the claim.
   */
  get quickstartGuideAction(): Locator {
    return this.page.getByRole('button', { name: 'Quickstart guide' });
  }

  /**
   * Wait until the Spans table has settled into one of its three terminal
   * states: at least one row, the onboarding panel, or "No matching results".
   *
   * `waitForReady()` cannot be used for this. It waits on the string "No traces
   * yet" and then blocks on a `Traces\s+\d+` KPI label, both of which are the
   * Traces tab's — against the Spans tab it waits out the full test timeout on
   * a page that finished rendering long before.
   *
   * Deliberately does NOT assert which state was reached: a helper that
   * insisted on rows could not be used by a spec whose subject is the empty
   * states, and one that accepted any of the three without the caller then
   * asserting would pass over a page that rendered the wrong one.
   */
  async waitForSpansReady(opts: { timeout?: number } = {}): Promise<void> {
    return test.step('Wait for the Spans table to settle', async () => {
      const timeout = opts.timeout ?? 30_000;
      await this.page
        .locator('tr[data-row-id]')
        .first()
        .or(this.onboardingEmptyState('spans'))
        .or(this.noMatchingResults)
        .first()
        .waitFor({ state: 'visible', timeout });
    });
  }

  /**
   * Open a thread's detail panel by id, returning the conversation panel POM.
   *
   * `traceId` sets the panel's `trace` param — the shape a deep link into one
   * turn of a conversation has. It is not a display detail: the panel treats the
   * selected trace as one it must keep listed whatever the hide preference says,
   * so it is the only way to reach that branch.
   */
  async openThreadById(
    threadId: string,
    opts: { traceId?: string } = {},
  ): Promise<ThreadPanelPage> {
    return test.step(
      `Open thread ${threadId}${opts.traceId ? ` on trace ${opts.traceId}` : ''}`,
      async () => {
        if (!this.projectId) {
          throw new Error('LogsPage.openThreadById: call gotoThreads(projectId) first');
        }
        const env = loadEnvConfig();
        const params = new URLSearchParams({ logsType: 'threads', thread: threadId });
        if (opts.traceId !== undefined) params.set('trace', opts.traceId);
        await this.page.goto(
          `${env.baseUrl}/${env.workspace}/projects/${this.projectId}/logs?${params}`,
        );
        return new ThreadPanelPage(this.page, threadId);
      },
    );
  }

  /**
   * Open a span's trace panel by clicking its row in the Spans table, the way a
   * user reaches one.
   *
   * By click rather than by URL, which is what separates it from
   * {@link openSpanById}, and that matters for a span: `handleRowClick`
   * on the Spans tab sets `trace` from the ROW's `trace_id` and `span` from its
   * id, so the trace the panel opens on is the page's own answer rather than
   * something the spec supplied. For a span whose trace does not exist that is
   * the whole question — a spec that navigated to a `?trace=` it had minted
   * itself would be asserting against a URL it wrote.
   *
   * The trace id is read back out of the URL for the same reason, and the panel
   * object is keyed on it so its own `waitForURL` matches.
   */
  async openSpanByRow(spanId: string): Promise<TracePanelPage> {
    return test.step(`Open span ${spanId} from its row`, async () => {
      const row = this.spanRow(spanId);
      await expect(row, 'exactly one row for this span').toHaveCount(1);
      await row.click();
      await this.page.waitForURL((url) => url.searchParams.get('span') === spanId);
      const traceId = new URL(this.page.url()).searchParams.get('trace') ?? '';
      expect(traceId, 'the row click named the trace the span was logged under').not.toBe('');
      return new TracePanelPage(this.page, traceId);
    });
  }

  /**
   * Every filter chip the bar currently renders, as the `data-testid` suffix of
   * each trigger, in rendered order.
   *
   * The suffix, not the chip id: `chipTestId` maps a snake_case id to a
   * kebab-case test id (`with_errors` -> `with-errors`) and that mapping has no
   * unambiguous inverse, so undoing it here would be guesswork. Callers compare
   * against the kebab spelling.
   *
   * The bar has no container test id, so the triggers are gathered by their
   * shared `filter-chip-` prefix and the non-chip test ids that share it are
   * removed by name. That list is explicit rather than pattern-matched: a new
   * one appearing should surface here as an unexpected entry a caller's
   * exact-set assertion fails on, not be silently swallowed by a looser rule.
   * The last three only exist while a chip popover is open, which is a state no
   * caller of this reads in — they are listed so that stays true by accident
   * rather than by luck.
   */
  async readRenderedChipIds(): Promise<string[]> {
    return test.step('Read the filter chips the bar renders', async () => {
      const NON_CHIP_TEST_IDS = new Set([
        'filter-chip-manager-trigger',
        'filter-chips-clear-all',
        'filter-chip-popover',
        'filter-chip-value-input',
        'filter-chip-key-input',
      ]);
      await this.page.getByTestId('filter-chip-manager-trigger').waitFor({ state: 'visible' });
      const testIds = await this.page
        .locator('[data-testid^="filter-chip"]')
        .evaluateAll((nodes) => nodes.map((node) => node.getAttribute('data-testid') ?? ''));
      return testIds
        .filter((testId) => testId !== '' && !NON_CHIP_TEST_IDS.has(testId))
        .map((testId) => testId.replace('filter-chip-', ''));
    });
  }
}
