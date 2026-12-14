import { test, expect, type Page, type Locator } from '@playwright/test';
import { loadEnvConfig } from '../config/env.config';
import { TracePanelPage } from './trace-panel.page';
import { ThreadPanelPage } from './thread-panel.page';
import { AddToDatasetDialogPage } from './add-to-dataset-dialog.page';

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

/**
 * `value` as a literal inside a `RegExp`, for the anchored exact-text lookups
 * the filter-chip suggestion helpers build.
 *
 * Needed because those values are user data: a metadata path or a tag may hold
 * a `.`, a `(` or a `+`, which would otherwise be read as regex syntax and
 * either match the wrong suggestion or throw.
 */
const escapeForRegExp = (value: string): string =>
  value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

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
    opts: { size?: number; timeRange?: string } = {},
  ): Promise<void> {
    return test.step(`Open Logs (Spans) for project ${projectId}`, async () => {
      this.projectId = projectId;
      const env = loadEnvConfig();
      const params = new URLSearchParams({ logsType: 'spans' });
      if (opts.size !== undefined) params.set('size', String(opts.size));
      if (opts.timeRange !== undefined) params.set('time_range', opts.timeRange);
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
  async readUrlFilters(type: 'traces' | 'spans'): Promise<LogsUrlFilter[] | null> {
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
    type: 'traces' | 'spans',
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
  async readPinnedChipIds(type: 'traces' | 'spans'): Promise<string[] | null> {
    return test.step(`Read the pinned chips stored for the ${type} table`, async () => {
      const key = `chips:pinnedConfig:logs.${type}`;
      const raw = await this.page.evaluate((k) => window.localStorage.getItem(k), key);
      if (raw === null) return null;
      return JSON.parse(raw) as string[];
    });
  }

  /**
   * The defaults the chip bar has already OFFERED for one table, read from the
   * store that records them.
   *
   * This is the key opik#9941 introduced (`chips:seenDefaultPinned:<tableId>`),
   * and it is what makes "a default added after the pins were saved is pinned
   * once" different from "defaults always win": a default listed here is never
   * re-pinned, so unpinning it sticks.
   *
   * Returned as the RAW parsed value rather than narrowed to `string[]`,
   * because its type is part of what a spec about this key asserts — the hook
   * guards it with `isArray` and rewrites a malformed value, so "it holds an
   * array again" is the assertion, and a signature promising an array could not
   * express it. `null` when the key has never been written.
   */
  async readSeenDefaultPinnedChips(type: 'traces' | 'spans'): Promise<unknown> {
    return test.step(`Read the seen default pins stored for the ${type} table`, async () => {
      const key = `chips:seenDefaultPinned:logs.${type}`;
      const raw = await this.page.evaluate((k) => window.localStorage.getItem(k), key);
      if (raw === null) return null;
      return JSON.parse(raw) as unknown;
    });
  }

  /**
   * Put one table's chip-pin storage into a chosen state, as a user who has
   * been using the app for a while already has it.
   *
   * There is no UI route to this. The behaviour opik#9941 fixed is invisible to
   * any session that starts with empty localStorage — which is every CI run and
   * every fresh Playwright profile — so the saved-pins precondition has to be
   * written directly. `undefined` leaves a key alone; `null` removes it, which
   * is the "this user saved pins before the default existed" state and is
   * distinct from writing an empty array.
   *
   * Values are JSON-encoded because that is how `use-local-storage-state`
   * stores them. `seenDefaultPinned` is typed `unknown` so a spec can write a
   * deliberately malformed value and assert the hook's guard.
   *
   * Requires a document on the app's origin already — call after a `goto`.
   * Does NOT reload: the hook reads the key on mount, so the caller decides
   * when the new state takes effect.
   */
  async seedChipPinStorage(
    type: 'traces' | 'spans',
    state: { pinned?: string[] | null; seenDefaultPinned?: unknown },
  ): Promise<void> {
    return test.step(`Seed the ${type} table's chip-pin storage`, async () => {
      await this.page.evaluate(
        ({ tableType, pinned, seen, hasPinned, hasSeen }) => {
          const pinnedKey = `chips:pinnedConfig:logs.${tableType}`;
          const seenKey = `chips:seenDefaultPinned:logs.${tableType}`;
          if (hasPinned) {
            if (pinned === null) window.localStorage.removeItem(pinnedKey);
            else window.localStorage.setItem(pinnedKey, JSON.stringify(pinned));
          }
          if (hasSeen) {
            if (seen === null) window.localStorage.removeItem(seenKey);
            else window.localStorage.setItem(seenKey, JSON.stringify(seen));
          }
        },
        {
          tableType: type,
          pinned: state.pinned ?? null,
          seen: state.seenDefaultPinned ?? null,
          // Passed explicitly: `undefined` ("leave this key alone") does not
          // survive the serialization boundary into the page, so an absent
          // option would be indistinguishable from an explicit removal.
          hasPinned: 'pinned' in state,
          hasSeen: 'seenDefaultPinned' in state,
        },
      );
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
   * The Input or Output preview cell of one row, on the Traces or Spans table.
   *
   * Both tables declare these columns as `input` and `output` and render them
   * with the shared `PrettyCell`, so the cell id the DataTable stamps is
   * `<rowId>_input` / `<rowId>_output` for a trace row and a span row alike —
   * hence one method keyed on the row id rather than two.
   *
   * What is in the cell is `prettifyMessage()`'s answer, not the payload: a
   * recognised chat shape previews as one line of its last relevant message,
   * and a shape no prettifier claims falls back to the whole payload
   * re-serialised as indented JSON. That fallback is why a spec about the
   * preview must assert the cell's EXACT text — "the cell contains my marker"
   * is satisfied by the raw-JSON fallback, which is the regression such a spec
   * exists to catch.
   *
   * Addressed by cell id rather than by column position: the column set and
   * order are user-configurable and persisted per project (`selected-columns`
   * in localStorage), so any `nth-child` lookup would be asserting on a
   * profile. `input` and `output` are both in `DEFAULT_TRACES_COLUMNS` and
   * `DEFAULT_SPANS_COLUMNS`, so a caller does not have to open the column
   * picker first — and a caller asserting on a count of 1 gets a loud failure
   * rather than a silent miss if a stored profile ever hid one.
   */
  payloadPreviewCell(rowId: string, field: 'input' | 'output'): Locator {
    return this.page.locator(`td[data-cell-id="${rowId}_${field}"]`);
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
   * The Estimated cost cell of a trace row.
   *
   * The same cell {@link explainCell} addresses under the `cost` kind, named
   * for what it renders rather than for the Ollie affordance that happens to
   * live in it — a spec asserting the table's own cost column should not have
   * to ask for an "explain cell". Delegates rather than repeating the
   * `data-cell-id` so the column id stays declared once, in `EXPLAIN_COLUMN`.
   */
  estimatedCostCell(traceId: string): Locator {
    return this.explainCell(traceId, 'cost');
  }

  /**
   * The amount rendered in a row's Estimated cost cell, as its own element.
   *
   * `rowId` is a trace id in the Traces view and a span id in the Spans view —
   * the shared `DataTable` stamps `data-cell-id="<rowId>_<columnId>"` either
   * way, which is why this takes a row id rather than naming one of the two.
   *
   * Scoped to the cell's value element rather than asserted on the whole cell,
   * because the cell also holds the Ollie "Explain cost" trigger: the cell's
   * own text reads "$0.53\nExplain", so an exact-text assertion on the cell
   * would be asserting the presence of an unrelated affordance, and a
   * substring one would let "$0.53" pass for "$0.537".
   *
   * Addressed through `data-cell-wrapper`, the attribute `CellWrapper` stamps
   * on the element that holds a cell's rendered value. Not a `data-testid`,
   * because these specs run against a pre-built deployment — a front-end
   * attribute added beside this POM would not exist in the build under test.
   */
  costCellAmount(rowId: string): Locator {
    return this.estimatedCostCell(rowId).locator('[data-cell-wrapper="true"] span');
  }

  /**
   * The cost-breakdown hover card, once open.
   *
   * Radix portals the card's content and gives it no role, name or test hook,
   * so it is addressed by the popper wrapper Radix itself stamps, narrowed to
   * the one carrying the breakdown table's own column header. The narrowing is
   * load-bearing: an ordinary tooltip is portalled into an identical wrapper,
   * and the cost cell renders a plain tooltip instead of this card whenever the
   * model-prices feature is off or the span resolved no price — so an
   * unnarrowed lookup would match the fallback tooltip and read its text as a
   * breakdown.
   */
  get costBreakdownCard(): Locator {
    return this.page
      .locator('[data-radix-popper-content-wrapper]')
      .filter({ has: this.page.getByText('Rate / 1M tok', { exact: true }) });
  }

  /**
   * Hover a row's Estimated cost amount and wait for its breakdown card.
   *
   * Hovers the amount itself, not the cell: `CostBreakdownHoverCard` wraps the
   * value element as its trigger, and the cell around it is a wider container
   * whose centre is not over the trigger at all — hovering the cell opens
   * nothing.
   *
   * Waits for the card's rate lines rather than for the card element, because
   * `SpanCostBreakdown` renders a skeleton first and resolves the rates through
   * a second request (`POST /v1/private/model-prices/resolve`). Returning on
   * the wrapper alone would hand back a card whose lines are still blank.
   */
  async openCostBreakdown(rowId: string): Promise<Locator> {
    return test.step(`Hover the Estimated cost amount of row ${rowId}`, async () => {
      await this.costCellAmount(rowId).hover();
      await expect(
        this.costBreakdownCard,
        'the cost-breakdown hover card opens with its rate table',
      ).toBeVisible({ timeout: 30_000 });
      return this.costBreakdownCard;
    });
  }

  /** Move the pointer off any hovered cell, closing an open hover card. */
  async closeCostBreakdown(): Promise<void> {
    return test.step('Move the pointer off the cost cell', async () => {
      await this.page.mouse.move(0, 0);
      await expect(this.costBreakdownCard).toBeHidden({ timeout: 15_000 });
    });
  }

  /**
   * The rate lines of the open cost-breakdown card, in render order.
   *
   * `CostLinesTable` is a bare CSS grid of `<span>`s — there is no row element
   * per line and no test hook — so the four columns are read as a flat list and
   * regrouped. The first four cells are the column headers and are dropped.
   *
   * Throws on a cell count that is not a multiple of four rather than
   * truncating: a grid that gained or lost a column would otherwise be
   * regrouped into lines that silently mis-attribute every rate.
   */
  async readCostBreakdownLines(): Promise<
    Array<{ field: string; tokens: string; rate: string; cost: string }>
  > {
    return test.step('Read the rate lines of the cost-breakdown card', async () => {
      const grid = this.costBreakdownCard
        .locator('div')
        .filter({ has: this.page.getByText('Rate / 1M tok', { exact: true }) })
        .last();
      const cells = (await grid.locator('> span').allInnerTexts()).map((t) => t.trim());
      if (cells.length % 4 !== 0) {
        throw new Error(
          `LogsPage.readCostBreakdownLines: the breakdown grid held ${cells.length} cells, which is not a whole number of 4-column lines — the card's column set has changed: ${JSON.stringify(cells)}`,
        );
      }
      const [, , , , ...body] = cells;
      const lines: Array<{ field: string; tokens: string; rate: string; cost: string }> = [];
      for (let i = 0; i < body.length; i += 4) {
        lines.push({ field: body[i], tokens: body[i + 1], rate: body[i + 2], cost: body[i + 3] });
      }
      return lines;
    });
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
   * The "All filters" manager's trigger — the one control the chip bar always
   * renders, whatever is pinned.
   *
   * Its presence is how a spec says "the chip bar came up at all", which an
   * assertion about a particular chip being absent cannot: a bar that never
   * rendered, and a bar that rendered without that chip, both satisfy
   * `toHaveCount(0)` on the chip.
   */
  get filterChipManagerTrigger(): Locator {
    return this.page.getByTestId('filter-chip-manager-trigger');
  }

  /**
   * The app's route-level failure card — what renders in place of the page when
   * something it depends on throws during render.
   *
   * Matched on the heading text because the card carries no `data-testid`, the
   * same idiom `CompareExperimentsPage` uses for it.
   */
  get appFailurePanel(): Locator {
    return this.page.getByRole('heading', { level: 3, name: 'Something went wrong' });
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
   * Wait until `chipId`'s own popover is the open one, WITHOUT clicking it.
   *
   * The counterpart to {@link openFilterChip} for the one route that opens a
   * chip as a side effect: picking an unpinned chip out of the "All filters"
   * manager both pins it and opens it (`FilterManagerPopover`'s
   * `onCloseAutoFocus` -> `onRequestOpenChip`), and for a chip whose value cell
   * is an autocomplete it also focuses that cell and drops its suggestion list.
   *
   * Asking `openFilterChip` for it from there is a fight, not a no-op: the chip
   * trigger toggles, so a click that lands while the popover is still mounting
   * closes it, and the recovery path presses Escape into the autocomplete cell,
   * which consumes the first press itself rather than passing it to the
   * popover. Observed on staging as a 10s timeout in which the final page state
   * had the chip open and expanded all along.
   *
   * So a caller that has just pinned a chip waits for the state the app is
   * already producing instead of asking for it a second time.
   */
  async waitForFilterChipOpen(chipId: string): Promise<void> {
    return test.step(`Wait for the "${chipId}" filter chip to be the open one`, async () => {
      const chip = this.filterChip(chipId);
      await expect(chip, `exactly one "${chipId}" chip on the bar`).toHaveCount(1);
      await expect(chip, `the "${chipId}" chip reports itself open`).toHaveAttribute(
        'aria-expanded',
        'true',
        { timeout: 30_000 },
      );
      await expect(
        this.filterChipPopover,
        `the "${chipId}" chip's popover is mounted`,
      ).toBeVisible({ timeout: 30_000 });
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
   */
  async closeFilterChip(): Promise<void> {
    return test.step('Close the open filter chip popover', async () => {
      const popover = this.filterChipPopover;
      await expect
        .poll(
          async () => {
            if (!(await popover.isVisible().catch(() => true))) return false;
            await this.page.keyboard.press('Escape');
            return popover.isVisible().catch(() => false);
          },
          { intervals: [100, 250, 500, 1000] },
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
   * The key cell of one of the open chip's rows — the left-hand input a keyed
   * chip (metadata, feedback scores) renders before its operator.
   */
  filterChipKeyInput(rowIndex = 0): Locator {
    return this.filterChipRow(rowIndex).getByTestId('filter-chip-key-input');
  }

  /** The value cell of one of the open chip's rows. */
  filterChipValueInput(rowIndex = 0): Locator {
    return this.filterChipRow(rowIndex).getByTestId('filter-chip-value-input');
  }

  /**
   * The suggestions the open autocomplete cell is offering, in render order.
   *
   * Addressed by role: `AutocompleteCell` builds its list out of cmdk
   * `CommandItem`s, which carry `role="option"` inside a single
   * `role="listbox"`, and the closed list is `aria-hidden` so it is not matched.
   * Returns `[]` when no list is open.
   */
  async readFilterChipSuggestions(): Promise<string[]> {
    const list = this.page.getByRole('listbox');
    if ((await list.count()) === 0) return [];
    return (await list.getByRole('option').allInnerTexts()).map((t) => t.trim());
  }

  /**
   * Type `text` into one autocomplete cell the way a user does, and return
   * whatever real suggestions it settles on — `[]` if none arrive in time.
   *
   * `pressSequentially`, not `fill()`: the whole point of a type-then-pick spec
   * is to go through the keystroke path. `fill()` sets the value in one shot,
   * which is how every existing filter spec in the estate applies a value and
   * precisely why none of them reaches the suggestion list at all.
   *
   * "Real" excludes the single "No match in recent …" option the cell renders
   * when its own options list is empty, which is both the still-loading state
   * and the state a shed options request leaves behind. A caller waiting for
   * merely a non-empty list would latch onto that placeholder and then assert
   * against a list that had nothing in it.
   *
   * Re-focuses the cell whenever it finds no list open at all: the list renders
   * only while the input holds focus, and focus is lost to the popover's own
   * repositioning and to re-renders while the options request is in flight.
   * That is a wait on state rather than a retry of the typing — the draft is
   * already in the cell, so focus alone reopens the list over it.
   *
   * Returns rather than asserts, so {@link suggestionsFor} can tell "not yet"
   * from "not coming" and recover. Not called directly by specs.
   */
  private async typeAndAwaitSuggestions(
    cell: Locator,
    text: string,
    timeoutMs: number,
  ): Promise<string[]> {
    const realSuggestions = async () =>
      (await this.readFilterChipSuggestions()).filter(
        (s) => !s.startsWith('No match in recent'),
      );

    await cell.click();
    await cell.pressSequentially(text, { delay: 50 });

    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const found = await realSuggestions();
      if (found.length > 0) return found;
      if (Date.now() >= deadline) return [];
      if ((await this.page.getByRole('listbox').count()) === 0) {
        await cell.focus().catch(() => {});
      }
      await this.page.waitForTimeout(500);
    }
  }

  /**
   * Open `chipId`, type `text` into its key or value autocomplete, and return
   * the suggestions it offers.
   *
   * Recovers from a shed options read. Every one of these lists is built from a
   * 100-row listing of the project's own rows — `GET /v1/private/traces` with a
   * `tags is_not_empty` filter for the Tags chip, the error-type listing for
   * Error type, the metadata paths read for Metadata — and those are rate
   * limited per workspace. When one is refused, react-query leaves the cell
   * with an empty options list and `isLoading` false, so the cell settles on its
   * "No match in recent …" placeholder and no amount of further waiting changes
   * anything. Observed on staging: the Tags cell holding the typed draft with
   * that placeholder as its only option, indefinitely.
   *
   * So a lookup that produced nothing is re-tried over a reload, after a
   * stand-off, exactly as {@link waitForReady} recovers a shed table read — and
   * for the same reason it stands off first: on staging an immediate reload is
   * shed again inside the same rate-limit window. The recovery is gated on the
   * read actually having been shed, so an options list that legitimately has no
   * match fails fast instead of spending three attempts proving it.
   *
   * `alreadyOpen` is for the chip that the "All filters" manager has just pinned
   * and therefore opened: clicking its trigger again is a fight (see
   * {@link waitForFilterChipOpen}). Only honoured on the first attempt — after
   * a reload the chip is closed like any other.
   */
  async suggestionsFor(
    chipId: string,
    cellKind: 'key' | 'value',
    text: string,
    opts: { alreadyOpen?: boolean; rowIndex?: number } = {},
  ): Promise<string[]> {
    return test.step(`Read the "${chipId}" autocomplete's suggestions for "${text}"`, async () => {
      const attempts = 3;
      const standoffMs = [5_000, 15_000];
      for (let attempt = 1; attempt <= attempts; attempt++) {
        if (attempt === 1 && opts.alreadyOpen) {
          await this.waitForFilterChipOpen(chipId);
        } else {
          await this.openFilterChip(chipId);
        }

        const cell =
          cellKind === 'key'
            ? this.filterChipKeyInput(opts.rowIndex)
            : this.filterChipValueInput(opts.rowIndex);
        const suggestions = await this.typeAndAwaitSuggestions(cell, text, 30_000);
        if (suggestions.length > 0) return suggestions;

        if (attempt === attempts || !(await this.listReadWasShed())) {
          throw new Error(
            `LogsPage.suggestionsFor: the "${chipId}" chip's ${cellKind} autocomplete offered no ` +
              `suggestion for "${text}" after ${attempt} attempt(s). Its options list is empty, ` +
              'which is either a project with no such values or an options read this run never ' +
              'got an answer to — the page requests made since the last load say which.',
          );
        }

        await this.page.waitForTimeout(standoffMs[Math.min(attempt - 1, standoffMs.length - 1)]);
        await this.page.reload();
        await expect(
          this.filterChipManagerTrigger,
          'the chip bar comes back after the reload',
        ).toBeVisible({ timeout: 60_000 });
      }
      // Unreachable: the loop either returns or throws.
      throw new Error('LogsPage.suggestionsFor: exhausted attempts without a verdict');
    });
  }

  /**
   * Click one of the open autocomplete's suggestions.
   *
   * Matched anchored and exact, never as a substring: the lists this drives
   * hold values that are prefixes of each other (`cujzebra` beside
   * `cujzenith`), so a `hasText` filter would resolve to whichever came first.
   * The count is asserted so an ambiguous match fails loudly instead of
   * silently picking the wrong suggestion.
   *
   * Waits for the list to close afterwards, which is the cell's own signal
   * that the pick was taken: `pick()` blurs the input, which is what closes
   * the popover.
   */
  async pickFilterChipSuggestion(label: string): Promise<void> {
    return test.step(`Pick the "${label}" suggestion`, async () => {
      const option = this.page
        .getByRole('listbox')
        .getByRole('option')
        .filter({ hasText: new RegExp(`^\\s*${escapeForRegExp(label)}\\s*$`) });
      await expect(option, `exactly one "${label}" suggestion is offered`).toHaveCount(1);
      await option.click();
      await expect(
        this.page.getByRole('listbox'),
        'the suggestion list closes once the pick is taken',
      ).toHaveCount(0, { timeout: 15_000 });
    });
  }

  /**
   * Unpin a chip from the "All filters" manager's Pinned section.
   *
   * The counterpart of {@link pinFilterChip}. The menu item is addressed by its
   * `aria-label` rather than by the chip's own label, because the Pinned
   * section renders the same label text as the Unpinned one — only the label
   * ("Unpin", or "Unpin and clear filter" once the chip holds a value) says
   * which section an item is in, and clicking the wrong one would PIN the chip
   * this is trying to remove.
   *
   * The manager is left open by the click (`onSelect` preventDefaults), so it
   * is dismissed before returning.
   */
  async unpinFilterChip(chipLabel: string): Promise<void> {
    return test.step(`Unpin the "${chipLabel}" filter chip`, async () => {
      await this.page.getByTestId('filter-chip-manager-trigger').click();
      const menu = this.page.getByRole('menu');
      await menu.waitFor({ state: 'visible' });
      const item = menu
        .getByRole('menuitem')
        .filter({ hasText: new RegExp(`^\\s*${escapeForRegExp(chipLabel)}`) })
        .filter({ has: this.page.locator('svg.lucide-pin, svg.lucide-pin-off') });
      await expect(
        item,
        `exactly one pinned "${chipLabel}" entry in the All filters menu`,
      ).toHaveCount(1);
      await item.click();
      await this.page.keyboard.press('Escape');
      await expect(menu, 'the All filters menu closes').toHaveCount(0, { timeout: 15_000 });
    });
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

  /**
   * Pin a chip that isn't shown by default by picking it from the "All filters"
   * manager. Selecting an item pins the chip and opens its popover, so callers
   * that follow with applyKeyedFilter() get a popover that's already open —
   * openFilterChip() tolerates that.
   */
  async pinFilterChip(menuItemLabel: string): Promise<void> {
    return test.step(`Pin the "${menuItemLabel}" filter chip`, async () => {
      await this.page.getByTestId('filter-chip-manager-trigger').click();
      const menu = this.page.getByRole('menu');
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
}
