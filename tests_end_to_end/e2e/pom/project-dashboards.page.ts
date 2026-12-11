import type { Page, Locator, Response } from '@playwright/test';
import { expect, test } from '@playwright/test';
import { loadEnvConfig } from '../config/env.config';
import { bulkDeleteButton, bulkDeleteSelected, selectRows } from './dashboards-table';

/** The dashboard the backend seeds in every project, as the list names it. */
export const DEFAULT_PROJECT_VIEW_NAME = 'Project overview';

/**
 * The seeded dashboard's three section titles, in the order the backend
 * template (`dashboards/project_overview.json` in opik-backend) declares them.
 */
export const DEFAULT_PROJECT_VIEW_SECTIONS = [
  'At a glance',
  'Volume, latency & cost',
  'Quality & conversations',
] as const;

/** How many widgets each of those sections carries: `[5, 3, 4]`. */
export const DEFAULT_PROJECT_VIEW_WIDGET_COUNTS = [5, 3, 4] as const;

/** The titles of the five "At a glance" stats cards, in template order. */
export const PROJECT_OVERVIEW_KPI_CARDS = [
  'Traces',
  'Errors',
  'Latency (p50)',
  'Latency (p99)',
  'Cost',
] as const;

/**
 * What `GET /v1/private/insights-views/pinned` answered: the requested pins that
 * still exist, and the dashboards the backend seeds for the project.
 */
export interface PinnedInsightsViews {
  pinned: Array<{ id: string; name: string }>;
  defaults: Array<{ id: string; name: string }>;
}

/**
 * A project's Dashboards pages: the list at
 * `/$workspaceName/projects/$projectId/dashboards` and one dashboard at
 * `/$workspaceName/projects/$projectId/dashboards/$dashboardId`.
 *
 * A different page from `DashboardsPage`, which models the workspace-level list
 * at `/$workspaceName/dashboards`. They read different collections (this one
 * `insights-views`, that one `dashboards`), which is the whole subject of the
 * scoping spec: a dashboard belongs to exactly one of them.
 *
 * Selectors are role- and text-based: this page object drives a deployed
 * release build, so a test hook added alongside it would not exist in the app
 * under test.
 */
export class ProjectDashboardsPage {
  constructor(
    private readonly page: Page,
    private readonly projectId: string,
  ) {}

  private get listUrl(): string {
    const env = loadEnvConfig();
    return `${env.baseUrl}/${env.workspace}/projects/${this.projectId}/dashboards`;
  }

  /**
   * Opens the list and waits for the project's own dashboards to come back
   * SUCCESSFULLY: a failed read renders the same as an empty one, so an absence
   * assertion made without this would pass against a 500. Armed BEFORE `goto`,
   * because the table issues the read on mount.
   */
  async goto(): Promise<void> {
    return test.step(`Open the Dashboards list for project ${this.projectId}`, async () => {
      const listed = this.waitForList();
      await this.page.goto(this.listUrl);
      await this.expectListLoaded(await listed);
    });
  }

  /** Opens one dashboard by id, the way a shared link does. */
  async gotoDashboard(dashboardId: string): Promise<void> {
    return test.step(`Open dashboard ${dashboardId} in project ${this.projectId}`, async () => {
      await this.page.goto(`${this.listUrl}/${encodeURIComponent(dashboardId)}`);
    });
  }

  /** Opens the list through a pre-redesign `?dashboardId=` link. */
  async gotoLegacyLink(dashboardId: string): Promise<void> {
    return test.step(`Open the legacy ?dashboardId=${dashboardId} link`, async () => {
      await this.page.goto(`${this.listUrl}?${new URLSearchParams({ dashboardId })}`);
    });
  }

  /**
   * Opens the list and waits for the sidebar's pinned read, which is what seeds
   * the project's default dashboards on the first visit and pins them in a
   * browser that has no pins for the project yet. Returns what it answered.
   */
  async gotoAndAwaitSeed(): Promise<PinnedInsightsViews> {
    return test.step(`Open the Dashboards list for project ${this.projectId} and await the seed`, async () => {
      const startedAt = Date.now();
      const pinnedRead = this.page.waitForResponse(
        (res) =>
          this.isProjectViewsRead(res) &&
          res.url().includes('/insights-views/pinned') &&
          res.request().timing().startTime >= startedAt,
        { timeout: 30_000 },
      );
      const listed = this.waitForList();
      await this.page.goto(this.listUrl);
      const pinned = await pinnedRead;
      expect(
        pinned.ok(),
        `the pinned read must succeed — got ${pinned.status()} from ${pinned.url()}`,
      ).toBe(true);
      const body = (await pinned.json()) as PinnedInsightsViews;
      await this.expectListLoaded(await listed);
      await this.expandSidebar();
      return body;
    });
  }

  /**
   * A narrow window starts the sidebar collapsed, which hides the pinned links
   * the specs read. The pinned read itself is sent either way.
   */
  private async expandSidebar(): Promise<void> {
    const expand = this.page.getByRole('complementary').getByRole('button', { name: 'Expand sidebar' });
    await this.page.getByRole('heading', { name: 'Dashboards', exact: true }).waitFor({ state: 'visible' });
    if (await expand.isVisible()) {
      await expand.click();
    }
  }

  private isProjectViewsRead(res: Response): boolean {
    return (
      res.url().includes('/v1/private/insights-views') &&
      res.url().includes(`project_id=${this.projectId}`)
    );
  }

  private waitForList() {
    return this.page.waitForResponse(
      (res) => this.isProjectViewsRead(res) && !res.url().includes('/insights-views/pinned'),
      { timeout: 30_000 },
    );
  }

  private expectListLoaded(listed: Response): void {
    expect(
      listed.ok(),
      `the project's insights-views list must load before the table is read — got ${listed.status()} from ${listed.url()}`,
    ).toBe(true);
  }

  /** Waits for the list page: its heading, on the list's own path. */
  async waitForReady(): Promise<void> {
    return test.step('Wait for the project Dashboards list', async () => {
      await this.page
        .getByRole('heading', { name: 'Dashboards', exact: true })
        .waitFor({ state: 'visible' });
      await this.page.waitForURL(() => this.currentDashboardId() === null);
    });
  }

  /** Waits for a dashboard page to render the dashboard named `name`. */
  async waitForDashboard(name: string): Promise<void> {
    return test.step(`Wait for the "${name}" dashboard`, async () => {
      await this.dashboardHeading(name).waitFor({ state: 'visible' });
    });
  }

  /** Pins or unpins a row from the table's pin column, which shows on row hover. */
  async toggleRowPin(name: string, pin: boolean): Promise<void> {
    return test.step(`${pin ? 'Pin' : 'Unpin'} "${name}" from the table`, async () => {
      const row = this.row(name);
      const toggle = row.getByRole('button', { name: pin ? 'Pin to the top' : 'Unpin', exact: true });
      await expect(async () => {
        await row.hover();
        await toggle.click({ timeout: 2_000 });
      }, 'the table re-sorts as pins land, so the hover-only button is retried').toPass();
      await expect(
        row.getByRole('button', { name: pin ? 'Unpin' : 'Pin to the top', exact: true }),
      ).toHaveAttribute('aria-pressed', String(pin));
    });
  }

  /** Opens a row's actions menu and picks one of its items. */
  async rowAction(name: string, action: 'Edit' | 'Duplicate' | 'Delete'): Promise<void> {
    return test.step(`${action} "${name}" from its row menu`, async () => {
      await this.row(name).getByRole('button', { name: 'Actions menu' }).click();
      await this.page.getByRole('menuitem', { name: action, exact: true }).click();
    });
  }

  /** Renames a dashboard through its row's Edit dialog. */
  async renameFromList(name: string, newName: string): Promise<void> {
    return test.step(`Rename "${name}" to "${newName}"`, async () => {
      await this.rowAction(name, 'Edit');
      const dialog = this.page.getByRole('dialog').filter({ hasText: 'Edit dashboard' });
      await dialog.getByPlaceholder('Dashboard name').fill(newName);
      await dialog.getByRole('button', { name: 'Update dashboard' }).click();
      await dialog.waitFor({ state: 'hidden' });
    });
  }

  /**
   * Ticks the named rows' selection checkboxes.
   *
   * The same shared `DashboardsTable` the workspace list renders, which is why
   * the mechanics live in `dashboards-table.ts` rather than being written once
   * here and once there.
   */
  async selectRows(names: string[]): Promise<void> {
    await selectRows(this.page, (name) => this.row(name), names);
  }

  /** Deletes the current selection through the toolbar control and its dialog. */
  async bulkDeleteSelected(): Promise<void> {
    await bulkDeleteSelected(this.page);
  }

  /** The toolbar's bulk-delete control, for asserting it is disabled with no selection. */
  get bulkDeleteControl(): Locator {
    return bulkDeleteButton(this.page);
  }

  /** Deletes a dashboard through its row menu and the confirmation. */
  async deleteFromList(name: string): Promise<void> {
    return test.step(`Delete "${name}"`, async () => {
      await this.rowAction(name, 'Delete');
      const confirm = this.page.getByRole('dialog').filter({ hasText: 'Delete dashboard' });
      await confirm.getByRole('button', { name: 'Delete dashboard' }).click();
      await confirm.waitFor({ state: 'hidden' });
    });
  }

  /** The dashboard ids this browser has pinned for the project. */
  async storedPins(workspace: string): Promise<string[]> {
    return this.page.evaluate(
      (key) => JSON.parse(localStorage.getItem(key) ?? '[]') as string[],
      `pins:dashboards:${workspace}:${this.projectId}`,
    );
  }

  /** The open dashboard's pin toggle, by the state it is in. */
  pinToggle(pinned: boolean): Locator {
    return this.page.getByRole('button', {
      name: pinned ? 'Unpin dashboard' : 'Pin dashboard',
      exact: true,
    });
  }

  dashboardHeading(name: string): Locator {
    return this.page.getByRole('heading', { level: 1, name, exact: true });
  }

  /** The `dashboardId` in the URL path, or null on the list. */
  currentDashboardId(): string | null {
    const match = new URL(this.page.url()).pathname.match(/\/dashboards\/([^/]+)$/);
    return match ? decodeURIComponent(match[1]) : null;
  }

  /** A list row by the dashboard's exact name. */
  row(name: string): Locator {
    return this.page
      .getByRole('row')
      .filter({ has: this.page.getByRole('cell', { name, exact: true }) });
  }

  /** Opens a dashboard from its list row and waits for the URL to name it. */
  async openFromList(name: string, expectedDashboardId: string): Promise<void> {
    return test.step(`Open dashboard ${expectedDashboardId} from the list`, async () => {
      const row = this.row(name);
      await expect(row, 'exactly one row for the dashboard').toHaveCount(1);
      await row.getByRole('cell', { name, exact: true }).click();
      await this.page.waitForURL(() => this.currentDashboardId() === expectedDashboardId);
    });
  }

  /**
   * A section heading on the rendered dashboard.
   *
   * This is how the page says *which* dashboard is on screen: each one renders
   * its own section titles, so two can never be mistaken for each other.
   *
   * Matched by the section header's ACCESSIBLE NAME rather than by its text,
   * because a section title is an inline-editable field: it renders the title
   * twice, once in the visible span and once in an `aria-hidden` mirror the input
   * sizes itself against. `getByText` resolves to both and fails strict mode, and
   * filtering the heading on its text does not help either — the header's own
   * inner text carries the title twice over for the same reason. The accessible
   * name is computed with `aria-hidden` subtrees excluded, so it carries the
   * title exactly once (followed by the header's "Add widget" action, which is
   * why this is a substring match and not an exact one).
   */
  sectionTitle(title: string): Locator {
    return this.page.getByRole('heading', { level: 3, name: title });
  }

  /**
   * One of the "At a glance" stats cards, addressed by the title in its header.
   *
   * Exact text inside a `dashboard-widget`: the card titles are short words that
   * appear as substrings of their neighbours' ("Cost" in "Estimated cost",
   * "Traces" in "Trace volume"), so a substring filter would match several
   * widgets at once.
   */
  kpiCard(title: string): Locator {
    return this.page
      .getByTestId('dashboard-widget')
      .filter({ has: this.page.getByText(title, { exact: true }) });
  }

  /**
   * The number one stats card is showing.
   *
   * A card renders three lines — its title, the metric's label, and the value —
   * and nothing else identifies the value: it is an unlabelled `div` with no
   * role, inside a widget that carries no test id of its own beyond the shared
   * `dashboard-widget`. So the card's text is read as a whole and the third line
   * taken, which is also what makes the wait correct: while the metric is
   * loading the card renders skeletons and only the title, so a three-line shape
   * IS the settled state. Polled rather than waited on a spinner, because the
   * skeleton is a bare `div` too.
   *
   * Returns the value verbatim, formatting included ("6", "0.4s", "-"), because
   * the comparison this exists for is between two renders of the same metric —
   * parsing it into a number would quietly let "0s" and "0" agree.
   */
  async kpiCardValue(title: string): Promise<string> {
    return test.step(`Read the "${title}" stats card`, async () => {
      const card = this.kpiCard(title);
      await expect(card, `exactly one "${title}" stats card`).toHaveCount(1);
      const lines = async () =>
        (await card.innerText())
          .split('\n')
          .map((line) => line.trim())
          .filter((line) => line.length > 0);
      await expect
        .poll(async () => (await lines()).length, {
          message: `the "${title}" card must settle on a title, a metric label and a value`,
          timeout: 30_000,
        })
        .toBe(3);
      const settled = await lines();
      expect(settled, `the "${title}" card's three lines`).toHaveLength(3);
      return settled[2];
    });
  }

  /** Every "At a glance" card's value, keyed by card title. */
  async kpiCardValues(): Promise<Record<string, string>> {
    return test.step('Read the "At a glance" stats cards', async () => {
      const values: Record<string, string> = {};
      for (const title of PROJECT_OVERVIEW_KPI_CARDS) {
        values[title] = await this.kpiCardValue(title);
      }
      return values;
    });
  }

  /**
   * Adds an Experiments Leaderboard widget to the open dashboard's "At a
   * glance" section, ranked on one feedback score, highest first.
   *
   * Three things are asserted rather than assumed as the panel is filled,
   * because each would otherwise leave a widget reading something else and the
   * caller none the wiser:
   *
   * - the ranking metric the editor offers for `scoreName` exists at all. The
   *   options come from `useExperimentsFeedbackScores`, which reads the score
   *   NAMES the project's experiments carry — so a seed whose rollups have not
   *   landed yet offers only "No ranking", and a widget added then would rank
   *   on nothing and still render three rows in creation order.
   * - the select really holds it afterwards.
   * - "High first" is the direction in force. It is also the component's
   *   default (`rankingDirection ?? true`), which is exactly why it is read
   *   back: a default that silently flipped would reverse every ranking
   *   assertion while leaving the test passing on the shape.
   *
   * Picking a ranking metric is enough to make the score's own column render:
   * `ExperimentsLeaderboardWidget` appends `rankingMetric` to the score columns
   * when the Columns section has not selected it. So this does not tick the
   * column separately — doing so would assert the same thing twice and couple
   * the POM to the Columns list's internals.
   */
  async addExperimentsLeaderboardWidget(scoreName: string): Promise<void> {
    return test.step(`Add an Experiments Leaderboard ranked on "${scoreName}"`, async () => {
      await this.sectionTitle('At a glance').getByRole('button', { name: 'Add widget' }).click();
      const panel = this.page.getByRole('dialog');
      await panel.getByRole('button', { name: 'Experiments Leaderboard', exact: true }).click();

      // The label the ranking options carry is the score name plus the " (avg)"
      // suffix `getScoreDisplayName` adds for a feedback score, which is also
      // the header the rendered column gets.
      const optionLabel = `${scoreName} (avg)`;
      const control = panel.getByLabel('Ranking metric');
      await expect(control, 'exactly one Ranking metric control').toHaveCount(1);
      await control.click();
      const popover = this.page.locator('[data-radix-popper-content-wrapper]');
      await popover.waitFor({ state: 'visible' });
      const option = popover.getByRole('option', { name: optionLabel, exact: true });
      await expect(
        option,
        `the editor offers "${optionLabel}" as a ranking metric — it only does once the ` +
          "project's experiments report that score, so this is also the proof the seed landed",
      ).toHaveCount(1);
      await option.click();
      await popover.waitFor({ state: 'hidden' });
      await expect(control, 'the ranking metric control holds the score').toContainText(optionLabel);
      await expect(
        panel.locator('[aria-label="High first"]'),
        'the ranking runs highest-first',
      ).toHaveAttribute('data-state', 'on');

      await panel.getByRole('button', { name: 'Add widget', exact: true }).click();
      await panel.waitFor({ state: 'hidden' });
    });
  }

  /**
   * The rendered Experiments Leaderboard widget.
   *
   * Addressed by the title `calculateTitle` generates for the widget type
   * ("Experiment leaderboard", singular) within the shared `dashboard-widget`
   * test id, so it cannot be confused with a neighbouring stats card: a widget
   * is a repeated, unlabelled container with no role of its own, which is what
   * the test id is there for.
   */
  leaderboardWidget(): Locator {
    return this.page
      .getByTestId('dashboard-widget')
      .filter({ has: this.page.getByText('Experiment leaderboard', { exact: true }) });
  }

  /**
   * The experiment ids of the leaderboard's rows, in the order they render.
   *
   * By id rather than by name, and in DOM order rather than sorted: the claim a
   * ranking test makes is about WHICH experiment is in WHICH position, and a
   * comparison of names could be satisfied by two experiments that happened to
   * share one. The shared `DataTable` stamps `data-row-id` from `getRowId`,
   * which for this widget is the experiment's own id.
   */
  async leaderboardRowIds(): Promise<string[]> {
    return test.step('Read the leaderboard rows in render order', async () => {
      return this.leaderboardWidget()
        .locator('tr[data-row-id]')
        .evaluateAll((rows) => rows.map((row) => row.getAttribute('data-row-id') ?? ''));
    });
  }

  /**
   * One leaderboard cell, addressed by the row's experiment id and the column.
   *
   * `data-cell-id` is `<rowId>_<columnId>`, and a feedback-score column's id is
   * `feedback_scores_<scoreName>` — note the UNDERSCORE: the table's column id
   * is the score column id with its dot replaced, so building this from
   * `feedback_scores.<name>` matches nothing. Addressing cells this way rather
   * than by position is what survives the column reordering this table supports
   * and persists per user.
   */
  leaderboardCell(experimentId: string, columnId: string): Locator {
    return this.leaderboardWidget().locator(
      `td[data-cell-id="${experimentId}_${columnId}"]`,
    );
  }

  /**
   * Anything on the page mentioning `text`, for asserting a foreign dashboard
   * left no trace.
   *
   * Deliberately page-wide and deliberately a substring: the claim being checked
   * is that none of another project's dashboard leaked here — not into the
   * heading, a section title, or a widget — so anything narrower or more
   * exact would be a weaker assertion than the one intended.
   */
  anyMentionOf(text: string): Locator {
    return this.page.getByText(text);
  }
}
