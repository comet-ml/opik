import { test, expect } from '@e2e/fixtures';
import { DashboardsPage } from '@e2e/pom/dashboards.page';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_NAME,
  DEFAULT_PROJECT_VIEW_SECTIONS,
} from '@e2e/pom/project-dashboards.page';

/**
 * Project dashboards stay in the project they were made in, and a `dashboardId`
 * from somewhere else falls back to the project's Dashboards list (OPIK-7791,
 * shipped in 2.2.60 by opik#8240).
 *
 * A project dashboard lives in a second collection — `insights-views`, keyed on
 * `project_id` — while the workspace Dashboards list reads `dashboards`, keyed on
 * nothing but the workspace. Every existing spec in this area drives the
 * workspace page, so nothing has ever exercised the project-scoped collection or
 * the page that renders it.
 *
 * Both failure directions cost something real, which is why each is asserted
 * from both ends. Scoping that is too loose leaks one project's view into another
 * — and since reading a view *by id* is not project-scoped, a shared link is the
 * path that does it. Scoping that is too tight takes people's dashboards away
 * from them. The fallback is the half with no coverage anywhere: the page has to
 * notice that the id it was handed belongs to another project and quietly land
 * on its own list instead of rendering someone else's view.
 *
 * The seed carries a workspace-scoped dashboard nobody touches as well, because
 * "the project view is not in the workspace list" would pass just as well against
 * a workspace list that was broken or empty.
 */
test.describe(
  'Project dashboard scoping',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    // Declared on the describe so it covers the fixture's four seed writes too.
    test.slow();

    test(
      'the scoped read returns the view to its own project and to no other, and the workspace collection never sees it',
      { tag: ['@cap:dashboards.list-dashboards'] },
      async ({ projectScopedDashboard, backendClient, testNamespace }) => {
        const { view, ownerProject, otherProject, workspaceDashboard } = projectScopedDashboard;

        await test.step('The seeded view really is attached to its project', async () => {
          // Without this the scoping assertions below could pass over a view the
          // backend attached to no project at all: absent from the other
          // project's list for the wrong reason, and absent from its own too.
          expect(view.projectId, 'the view names the project it was created in').toBe(
            ownerProject.id,
          );
          expect(view.scope, 'the view sits in the project-scoped collection').toBe('insights');
        });

        await test.step("The owner project's scoped read returns it, exactly once", async () => {
          const mine = (await backendClient.listInsightsViews({ projectId: ownerProject.id }))
            .filter((d) => d.name.startsWith(testNamespace))
            .map((d) => d.name);
          // Narrowed to this run's prefix and then compared as a whole set, not
          // searched: a read that also handed back the workspace-scoped
          // dashboard, or a second run's view, would still contain this one.
          expect(mine, "this run's views under the owner project").toEqual([view.name]);
        });

        await test.step("The other project's scoped read returns nothing of this run's", async () => {
          const theirs = await backendClient.listInsightsViews({ projectId: otherProject.id });
          expect(
            theirs.filter((d) => d.name.startsWith(testNamespace)).map((d) => d.name),
            "this run's views under a project that owns none",
          ).toEqual([]);

          // And nothing belonging to any other project either. The prefix filter
          // above only speaks for this run; this speaks for the scoping itself,
          // which is what a leak would break. Views carrying no project at all
          // are the documented legacy carve-out and are allowed through.
          const foreign = theirs.filter(
            (d) => d.projectId !== null && d.projectId !== otherProject.id,
          );
          expect(
            foreign.map((d) => ({ name: d.name, projectId: d.projectId })),
            'views belonging to another project must not appear in this one',
          ).toEqual([]);
        });

        await test.step('The workspace collection carries the workspace dashboard and not the project view', async () => {
          const workspaceNames = (await backendClient.listDashboardsWithPrefix(testNamespace)).map(
            (d) => d.name,
          );
          // The positive control and the negative claim in one assertion: the
          // workspace-scoped dashboard is there, the project-scoped view is not,
          // and an empty or broken list satisfies neither.
          expect(workspaceNames, "this run's workspace-scoped dashboards").toEqual([
            workspaceDashboard.name,
          ]);
        });
      },
    );

    test(
      'the list offers the dashboard in its own project and opens it, and does not offer it in another',
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ projectScopedDashboard, page }) => {
        const { view, viewSectionTitle, ownerProject, otherProject } = projectScopedDashboard;

        const owner = new ProjectDashboardsPage(page, ownerProject.id);

        await test.step("The list offers this project's own dashboard", async () => {
          await owner.goto();
          await owner.waitForReady();
          await expect(
            owner.row(view.name),
            "the view created in this project is listed in this project",
          ).toHaveCount(1);
        });

        await test.step('Opening it renders that dashboard', async () => {
          await owner.openFromList(view.name, view.id);
          await owner.waitForDashboard(view.name);
          // Which dashboard is actually rendered, not merely which id is in the
          // URL: the seeded view carries a section of its own, and the
          // project's seeded Project overview carries "At a glance".
          await expect(
            owner.sectionTitle(viewSectionTitle),
            "the opened dashboard renders its own section",
          ).toBeVisible();
          await expect(
            owner.sectionTitle(DEFAULT_PROJECT_VIEW_SECTIONS[0]),
            'Project overview is not the dashboard on screen',
          ).toBeHidden();
        });

        const other = new ProjectDashboardsPage(page, otherProject.id);

        await test.step("The other project's list does not offer it", async () => {
          // The positive control: the first visit seeds and pins the project's
          // Project overview, and the table lists pinned dashboards, so an
          // empty or still-loading table fails here rather than passing below.
          await other.gotoAndAwaitSeed();
          await other.waitForReady();
          await expect(
            other.row(DEFAULT_PROJECT_VIEW_NAME),
            "the other project's own seeded dashboard is listed",
          ).toBeVisible();
          await expect(
            other.row(view.name),
            "another project's view must not be listed here",
          ).toHaveCount(0);
        });
      },
    );

    test(
      'a pre-redesign ?dashboardId= link opens the dashboard at its own path',
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ projectScopedDashboard, page }) => {
        const { view, viewSectionTitle, ownerProject } = projectScopedDashboard;
        const owner = new ProjectDashboardsPage(page, ownerProject.id);

        await owner.gotoLegacyLink(view.id);

        await expect
          .poll(() => owner.currentDashboardId(), {
            message: 'the legacy link must redirect to the dashboard path',
            timeout: 30_000,
          })
          .toBe(view.id);
        await owner.waitForDashboard(view.name);
        await expect(owner.sectionTitle(viewSectionTitle)).toBeVisible();
      },
    );

    test(
      "a dashboardId belonging to another project falls back to the project's Dashboards list",
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ projectScopedDashboard, page }) => {
        const { view, viewSectionTitle, otherProject } = projectScopedDashboard;

        const other = new ProjectDashboardsPage(page, otherProject.id);

        await test.step("Open the foreign dashboard's path under the other project", async () => {
          // The shape a shared link has. Reading a view by id is not project
          // scoped server-side, so the page receives the foreign dashboard and
          // has to decline it.
          await other.gotoDashboard(view.id);
        });

        await test.step('The URL settles on the list', async () => {
          await expect
            .poll(() => other.currentDashboardId(), {
              message: 'the foreign dashboardId must be dropped for the list',
              timeout: 30_000,
            })
            .toBeNull();
        });

        await test.step('The list is what renders, with no trace of the foreign dashboard', async () => {
          await other.waitForReady();
          // Page-wide on purpose: the failure being excluded is another
          // project's dashboard rendering here in any form.
          await expect(
            other.anyMentionOf(view.name),
            "the foreign dashboard's name must not appear anywhere on this page",
          ).toHaveCount(0);
          await expect(
            other.anyMentionOf(viewSectionTitle),
            "the foreign dashboard's section must not render here",
          ).toHaveCount(0);
        });
      },
    );

    test(
      'the workspace Dashboards list shows the workspace dashboard and not the project one',
      { tag: ['@cap:dashboards.list-dashboards'] },
      async ({ projectScopedDashboard, page, testNamespace }) => {
        const { view, workspaceDashboard } = projectScopedDashboard;
        const dashboards = new DashboardsPage(page);

        await dashboards.goto();
        await dashboards.waitForReady();

        // One filter on the run's own prefix, which both seeded names share, so
        // the two claims below are read off the same rendered list. Filtering
        // twice would leave the second read depending on whether the POM had
        // replaced the first filter row or appended to it.
        await dashboards.applyListFilter('Name', 'contains', testNamespace);

        await test.step('The workspace-scoped dashboard is listed', async () => {
          // The positive control. Without it "the project view is absent" would
          // also be satisfied by a list that rendered nothing at all — the table
          // shows a failed request as "No matching results", not as an error.
          await expect(dashboards.row(workspaceDashboard.name)).toBeVisible();
          await expect(page.getByText('No matching results')).toBeHidden();
        });

        await test.step('The project-scoped view is not', async () => {
          await expect(
            dashboards.row(view.name),
            'a project-scoped dashboard must not appear in the workspace list',
          ).toHaveCount(0);
        });
      },
    );
  },
);
