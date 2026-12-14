import { test, expect } from '@e2e/fixtures';
import { loadEnvConfig } from '@e2e/config/env.config';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_NAME,
  DEFAULT_PROJECT_VIEW_SECTIONS,
  DEFAULT_PROJECT_VIEW_WIDGET_COUNTS,
} from '@e2e/pom/project-dashboards.page';
import { SidebarNav } from '@e2e/pom/sidebar.page';
import type { InsightsViewRef } from '@e2e/core/backend';

async function projectViews(
  backendClient: { listInsightsViews: (args: { projectId?: string }) => Promise<InsightsViewRef[]> },
  projectId: string,
): Promise<Array<{ id: string; name: string }>> {
  return (await backendClient.listInsightsViews({ projectId }))
    .filter((v) => v.projectId === projectId)
    .map((v) => ({ id: v.id, name: v.name }));
}

/**
 * Every project gets a "Project overview" dashboard the first time its pages are
 * opened (OPIK-9552). The sidebar's pinned read, `GET
 * /v1/private/insights-views/pinned`, creates it from a backend template once
 * per project and returns it as a default; a browser with no pins for the
 * project pins it.
 *
 * It is a real insights view, so every claim about what was stored is read back
 * by id rather than inferred from the page, and the stats cards are checked
 * against the seeded traces: a template whose widgets came out wrong still
 * renders a card with a number in it.
 *
 * The project fixture deletes the project's insights views at teardown, since
 * nothing cascades to them from the project.
 */
test.describe(
  'Project overview — seeded on the first visit',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    test.slow();

    test(
      'the first visit creates Project overview, pins it in the sidebar, and it reads the project traces',
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ projectOverviewTraces, backendClient, page }) => {
        const { project, traceCount } = projectOverviewTraces;
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);

        await test.step('The project owns no dashboard yet', async () => {
          expect(
            await projectViews(backendClient, project.id),
            'a fresh project starts with no insights views',
          ).toEqual([]);
        });

        const seeded = await dash.gotoAndAwaitSeed();
        await dash.waitForReady();

        const overviewId = await test.step('The pinned read returns Project overview as the default', async () => {
          expect(
            seeded.defaults.map((d) => d.name),
            "the project's defaults",
          ).toEqual([DEFAULT_PROJECT_VIEW_NAME]);
          return seeded.defaults[0].id;
        });

        await test.step('It is stored as the project\'s only dashboard, built from the template', async () => {
          expect(
            await projectViews(backendClient, project.id),
            'one visit created exactly one dashboard',
          ).toEqual([{ id: overviewId, name: DEFAULT_PROJECT_VIEW_NAME }]);

          const stored = await backendClient.getInsightsView(overviewId);
          expect(stored, `Project overview ${overviewId} must be readable by id`).not.toBeNull();
          expect(stored!.scope, 'the project-scoped collection').toBe('insights');
          expect(stored!.projectId, 'the project it was seeded for').toBe(project.id);
          expect(
            stored!.sections.map((s) => s.title),
            "the template's sections, in order",
          ).toEqual([...DEFAULT_PROJECT_VIEW_SECTIONS]);
          expect(
            stored!.sections.map((s) => s.widgetTitles.length),
            "every template widget, in its section",
          ).toEqual([...DEFAULT_PROJECT_VIEW_WIDGET_COUNTS]);
        });

        await test.step('It is listed and pinned in the sidebar', async () => {
          await expect(dash.row(DEFAULT_PROJECT_VIEW_NAME)).toHaveCount(1);
          await expect(
            sidebar.link(DEFAULT_PROJECT_VIEW_NAME),
            'the sidebar links the pinned Project overview',
          ).toBeVisible();
        });

        await test.step('The sidebar link opens it', async () => {
          await sidebar.link(DEFAULT_PROJECT_VIEW_NAME).click();
          await page.waitForURL(() => dash.currentDashboardId() === overviewId);
          await dash.waitForDashboard(DEFAULT_PROJECT_VIEW_NAME);
          await expect(dash.pinToggle(true), 'the dashboard shows as pinned').toBeVisible();
          for (const section of DEFAULT_PROJECT_VIEW_SECTIONS) {
            await expect(dash.sectionTitle(section), `the "${section}" section`).toBeVisible();
          }
        });

        await test.step('Its stats cards read the seeded traces', async () => {
          const values = await dash.kpiCardValues();
          expect(values['Traces'], 'the Traces card counts the seeded traces').toBe(
            String(traceCount),
          );
          expect(values['Errors'], 'none of the seeded traces errored').toBe('0');
        });
      },
    );

    test(
      'a later visit seeds nothing new, an unpinned Project overview stays unpinned, and a deleted one is not recreated',
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ project, backendClient, page }) => {
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);

        const overviewId = await test.step('The first visit seeds it', async () => {
          const seeded = await dash.gotoAndAwaitSeed();
          expect(seeded.defaults.map((d) => d.name)).toEqual([DEFAULT_PROJECT_VIEW_NAME]);
          return seeded.defaults[0].id;
        });

        await test.step('A second visit returns the same dashboard and creates no other', async () => {
          const again = await dash.gotoAndAwaitSeed();
          expect(again.defaults.map((d) => d.id), 'the same default').toEqual([overviewId]);
          expect(
            (await projectViews(backendClient, project.id)).map((v) => v.id),
            'still one dashboard',
          ).toEqual([overviewId]);
        });

        await test.step('Unpin it from its page', async () => {
          await dash.gotoDashboard(overviewId);
          await dash.waitForDashboard(DEFAULT_PROJECT_VIEW_NAME);
          await dash.pinToggle(true).click();
          await expect(dash.pinToggle(false)).toBeVisible();
          await expect(sidebar.link(DEFAULT_PROJECT_VIEW_NAME)).toHaveCount(0);
        });

        await test.step('After a reload it stays unpinned, though it is still the default', async () => {
          const reloaded = await dash.gotoAndAwaitSeed();
          await dash.waitForReady();
          expect(reloaded.defaults.map((d) => d.id), 'still the default').toEqual([overviewId]);
          await expect(dash.row(DEFAULT_PROJECT_VIEW_NAME), 'still listed').toHaveCount(1);
          expect(
            await dash.storedPins(loadEnvConfig().workspace),
            'the stored unpin is kept, so the default is not pinned again',
          ).toEqual([]);
          await expect(
            sidebar.link(DEFAULT_PROJECT_VIEW_NAME),
            'not pinned again',
          ).toHaveCount(0);
        });

        await test.step('Once deleted, a visit does not recreate it', async () => {
          await backendClient.deleteInsightsView(overviewId);
          const afterDelete = await dash.gotoAndAwaitSeed();
          expect(afterDelete.defaults, 'no default once it was deleted').toEqual([]);
          expect(await projectViews(backendClient, project.id), 'nothing recreated').toEqual([]);
        });
      },
    );
  },
);
