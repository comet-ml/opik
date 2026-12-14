import { test, expect } from '@e2e/fixtures';
import { loadEnvConfig } from '@e2e/config/env.config';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_NAME,
} from '@e2e/pom/project-dashboards.page';
import { SidebarNav } from '@e2e/pom/sidebar.page';

/**
 * Pinning project dashboards into the sidebar (OPIK-9552): from the table's pin
 * column and from a dashboard's own Pinned pill, the sidebar's three-item limit
 * behind "Show all", a dashboard created from the sidebar "+" (not pinned), a
 * rename reaching both the table and the sidebar, and a delete that unpins.
 *
 * Every dashboard is seeded through the REST client in the `project` fixture's
 * project; the project fixture deletes the project's dashboards at teardown.
 */
test.describe(
  'Project dashboards — pins in the sidebar',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    test(
      'pinning from the table and unpinning from the dashboard page updates the sidebar',
      { tag: ['@cap:dashboards.pin-dashboard'] },
      async ({ project, backendClient, testNamespace, page }) => {
        const view = await backendClient.createInsightsView({
          name: `${testNamespace}-pin`,
          projectId: project.id,
        });
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);

        await dash.gotoAndAwaitSeed();

        await dash.toggleRowPin(view.name, true);
        await expect(sidebar.link(view.name), 'the table pin reaches the sidebar').toBeVisible();

        await sidebar.link(view.name).click();
        await dash.waitForDashboard(view.name);
        await dash.pinToggle(true).click();
        await expect(dash.pinToggle(false), 'the pill shows the dashboard as unpinned').toBeVisible();
        await expect(sidebar.link(view.name), 'the pill unpin reaches the sidebar').toHaveCount(0);

        await dash.goto();
        await dash.waitForReady();
        await dash.row(view.name).hover();
        await expect(
          dash.row(view.name).getByRole('button', { name: 'Pin to the top', exact: true }),
          'the table shows the dashboard as unpinned',
        ).toBeVisible();
      },
    );

    test(
      'the sidebar shows three pins and the rest behind Show all',
      { tag: ['@cap:dashboards.pin-dashboard'] },
      async ({ project, backendClient, testNamespace, page }) => {
        const names: string[] = [];
        for (let i = 0; i < 4; i++) {
          const view = await backendClient.createInsightsView({
            name: `${testNamespace}-many-${i}`,
            projectId: project.id,
          });
          names.push(view.name);
        }
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);
        const aside = page.getByRole('complementary');
        const allPinned = [DEFAULT_PROJECT_VIEW_NAME, ...names];
        const visibleLinks = async () => {
          let count = 0;
          for (const name of allPinned) {
            count += await sidebar.link(name).count();
          }
          return count;
        };

        await dash.gotoAndAwaitSeed();
        for (const name of names) {
          await dash.toggleRowPin(name, true);
        }

        await expect.poll(visibleLinks, { message: 'three pins before Show all' }).toBe(3);
        await aside.getByRole('button', { name: `Show all ${allPinned.length}` }).click();
        await expect.poll(visibleLinks, { message: 'every pin after Show all' }).toBe(allPinned.length);
        await aside.getByRole('button', { name: 'Show less' }).click();
        await expect.poll(visibleLinks, { message: 'three pins after Show less' }).toBe(3);
      },
    );

    test(
      'a dashboard created from the sidebar opens and is not pinned',
      { tag: ['@cap:dashboards.create-dashboard'] },
      async ({ project, testNamespace, page }) => {
        const name = `${testNamespace}-from-sidebar`;
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);

        await dash.gotoAndAwaitSeed();
        await page.getByRole('complementary').getByRole('button', { name: 'Create dashboard' }).click();
        const dialog = page.getByRole('dialog').filter({ hasText: 'Create dashboard' });
        await dialog.getByPlaceholder('Dashboard name').fill(name);
        await dialog.getByRole('button', { name: 'Create dashboard' }).click();

        await dash.waitForDashboard(name);
        expect(dash.currentDashboardId(), 'the new dashboard opened').not.toBeNull();
        await expect(dash.pinToggle(false), 'the new dashboard is not pinned').toBeVisible();
        await expect(sidebar.link(name)).toHaveCount(0);
      },
    );

    test(
      'renaming a pinned dashboard shows the new name in the table and the sidebar',
      { tag: ['@cap:dashboards.edit-dashboard'] },
      async ({ project, backendClient, testNamespace, page }) => {
        const view = await backendClient.createInsightsView({
          name: `${testNamespace}-before`,
          projectId: project.id,
        });
        const renamed = `${testNamespace}-after`;
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);

        await dash.gotoAndAwaitSeed();
        await dash.toggleRowPin(view.name, true);
        await expect(sidebar.link(view.name)).toBeVisible();

        await dash.renameFromList(view.name, renamed);

        await expect(dash.row(renamed), 'the table shows the new name').toHaveCount(1);
        await expect(dash.row(view.name)).toHaveCount(0);
        await expect(sidebar.link(renamed), 'the sidebar shows the new name').toBeVisible();
        await expect(sidebar.link(view.name)).toHaveCount(0);
      },
    );

    test(
      'deleting a pinned dashboard unpins it',
      { tag: ['@cap:dashboards.delete-dashboard'] },
      async ({ project, backendClient, testNamespace, page }) => {
        const view = await backendClient.createInsightsView({
          name: `${testNamespace}-delete`,
          projectId: project.id,
        });
        const bystander = await backendClient.createInsightsView({
          name: `${testNamespace}-keep`,
          projectId: project.id,
        });
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);
        const { workspace } = loadEnvConfig();

        await dash.gotoAndAwaitSeed();
        await dash.toggleRowPin(view.name, true);
        await dash.toggleRowPin(bystander.name, true);
        await expect(sidebar.link(view.name)).toBeVisible();
        await expect(sidebar.link(bystander.name)).toBeVisible();
        expect(await dash.storedPins(workspace)).toEqual(
          expect.arrayContaining([view.id, bystander.id]),
        );

        await dash.deleteFromList(view.name);

        await expect(dash.row(view.name), 'the row is gone').toHaveCount(0);
        await expect(sidebar.link(view.name), 'the sidebar link is gone').toHaveCount(0);
        await expect
          .poll(() => dash.storedPins(workspace), { message: 'the pin is forgotten' })
          .not.toContain(view.id);
        expect(await backendClient.getInsightsView(view.id), 'deleted on the backend').toBeNull();

        await expect(dash.row(bystander.name), 'the other pinned dashboard is still listed').toHaveCount(1);
        await expect(sidebar.link(bystander.name), 'and still in the sidebar').toBeVisible();
        expect(await dash.storedPins(workspace), 'and still pinned').toContain(bystander.id);
      },
    );

    test(
      'an experiment leaderboard on a project dashboard lists only that project and ignores the time range',
      { tag: ['@cap:dashboards.add-widget'] },
      async ({ projectLeaderboardExperiments, page }) => {
        const { project, ownExperimentName, otherExperimentName } = projectLeaderboardExperiments;
        const dash = new ProjectDashboardsPage(page, project.id);
        const seeded = await dash.gotoAndAwaitSeed();
        const overviewId = seeded.defaults[0].id;

        await dash.openFromList(DEFAULT_PROJECT_VIEW_NAME, overviewId);
        await dash.waitForDashboard(DEFAULT_PROJECT_VIEW_NAME);

        await dash.sectionTitle('At a glance').getByRole('button', { name: 'Add widget' }).click();
        const panel = page.getByRole('dialog');
        await panel
          .getByRole('button', { name: 'Experiments Leaderboard', exact: true })
          .click();

        await expect(
          panel.getByText(ownExperimentName, { exact: true }),
          "the project's own experiment is listed",
        ).toBeVisible();
        await expect(
          panel.getByText(otherExperimentName, { exact: true }),
          "another project's experiment is not listed",
        ).toHaveCount(0);
        await panel.getByRole('button', { name: 'Add widget', exact: true }).click();
        await panel.waitFor({ state: 'hidden' });

        const leaderboard = page
          .getByTestId('dashboard-widget')
          .filter({ has: page.getByText(ownExperimentName, { exact: true }) });
        await expect(leaderboard, 'the leaderboard landed on the dashboard').toHaveCount(1);
        await expect(
          leaderboard.getByText('Ignores time range', { exact: true }),
          'the added leaderboard is tagged as ignoring the time range',
        ).toBeVisible();
      },
    );
  },
);
