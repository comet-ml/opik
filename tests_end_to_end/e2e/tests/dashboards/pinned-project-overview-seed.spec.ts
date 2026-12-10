import { test, expect } from '@e2e/fixtures';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_ID,
  DEFAULT_PROJECT_VIEW_NAME,
  DEFAULT_PROJECT_VIEW_SECTIONS,
  DEFAULT_PROJECT_VIEW_WIDGET_COUNTS,
} from '@e2e/pom/project-dashboards.page';
import type { BackendClient } from '@e2e/core/backend';

/**
 * The first read of `GET /v1/private/insights-views/pinned` for a project
 * creates that project's own "Project overview" insights view, and what it
 * creates has to be the dashboard the front end would have drawn from its
 * built-in template (OPIK-9552, shipped by opik#10253).
 *
 * The seed is a server-side PORT of a front-end constant: the backend stores
 * `resources/dashboards/project_overview.json` and the template the page renders
 * read-only lives in `lib/dashboard/templates.ts`. Two copies of the same
 * twelve widgets in two languages in two modules, with nothing holding them
 * together. `InsightsViewsResourceTest` covers the half that is checkable
 * server-side — the view is created once, it is scoped to its project, a
 * deleted one is not recreated, and `config.sections` has size three — and
 * stops exactly where this spec starts: a widget whose `metric` drifted between
 * the two files is still a widget in a section of the right size, so it renders
 * as a card with a number in it and nothing anywhere fails.
 *
 * Which is why the comparison here is against the BUILT-IN RENDER of the same
 * project rather than against literals. Both views are drawn by the same page
 * over the same six traces, so every number a user reads first has one correct
 * answer and the two renders must agree on it card for card. A widget pointing
 * at the wrong metric, a section that lost one, or a layout that came out in a
 * different order all show up as a disagreement; a list of expected strings in
 * this file would instead keep passing against whichever of the two files
 * someone edited next.
 *
 * `Add section` is the positive control for the switch itself. The two renders
 * are supposed to be indistinguishable, so "they agree" is only worth anything
 * if the page really moved from one to the other — and the stored view is
 * editable where the template is read-only, which is the single thing that
 * differs between them.
 */
/**
 * The views the project itself OWNS, as `{ id, name }` in listing order.
 *
 * `GET /v1/private/insights-views?project_id=X` answers with the project's own
 * views AND every view that belongs to no project (`project_id: null`), which
 * is how an unassigned view stays reachable from any project. On a clean local
 * workspace those are the same set, which is why this spec originally compared
 * the raw listing; on the shared staging workspace it is not — a
 * `project_id: null` view left behind by a QA run three weeks earlier is
 * returned for every fresh project, and nothing cascades to an insights view
 * (`global-teardown`'s prefix sweep does not know the collection), so it will
 * be returned for every future one too.
 *
 * Narrowing by `projectId` keeps the assertion the spec is making — "this
 * project holds exactly the one view the server seeded for it" — without it
 * also asserting that the workspace is empty, which is not this spec's subject
 * and not something it can control. The scoping itself is still checked, by
 * `detail.projectId` below and by `InsightsViewsResourceTest` server-side.
 */
async function ownViews(
  backendClient: BackendClient,
  projectId: string,
): Promise<Array<{ id: string; name: string }>> {
  const views = await backendClient.listInsightsViews({ projectId });
  return views
    .filter((v) => v.projectId === projectId)
    .map((v) => ({ id: v.id, name: v.name }));
}

/** {@link ownViews}, by name only. */
async function ownViewNames(
  backendClient: BackendClient,
  projectId: string,
): Promise<string[]> {
  return (await ownViews(backendClient, projectId)).map((v) => v.name);
}

test.describe(
  'Project overview — the view the server seeds for a project',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    // The template renders twelve widgets, each issuing its own metrics read on
    // mount, and this test renders it twice — once as the template and once as
    // the seeded view.
    test.slow();

    test(
      'the seeded view renders the same sections, widgets and numbers as the built-in template',
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ pinnedOverviewProject, registerInsightsViewCleanup, backendClient, page }) => {
        const { project, expectedCardValues } = pinnedOverviewProject;
        const templateWidgetTotal = DEFAULT_PROJECT_VIEW_WIDGET_COUNTS.reduce(
          (total, count) => total + count,
          0,
        );

        await test.step('The project owns no insights view yet', async () => {
          // The whole list rather than a search for the name: a project that
          // already held a "Project overview" view would make everything below
          // it an assertion about that one instead of about the seed.
          expect(
            await ownViewNames(backendClient, project.id),
            'a fresh project starts with no insights views of its own',
          ).toEqual([]);
        });

        const seededId = await test.step(
          'One read of /pinned reports a default the project did not have',
          async () => {
            const pinnedViews = await backendClient.getPinnedInsightsViews({
              projectId: project.id,
            });
            // Nothing was asked for by id, so `pinned` has to be empty — and it
            // is asserted rather than ignored because the endpoint can return
            // the same view under both lists, and a client that rendered the
            // concatenation would show the user this view twice.
            expect(pinnedViews.pinned, 'nothing was pinned by id, so nothing comes back pinned')
              .toEqual([]);
            expect(
              pinnedViews.defaults.map((v) => v.name),
              "the project's defaults after one read",
            ).toEqual([DEFAULT_PROJECT_VIEW_NAME]);
            return pinnedViews.defaults[0].id;
          },
        );
        // Registered immediately: the read above is a WRITE, nothing cascades to
        // an insights view, and global-teardown's prefix sweep does not know the
        // collection — nor would it match a name the server chose.
        registerInsightsViewCleanup(seededId);

        const seeded = await test.step(
          '…and that default is a real, project-scoped view the server authored',
          async () => {
            expect(
              await ownViews(backendClient, project.id),
              'one read created exactly one view',
            ).toEqual([{ id: seededId, name: DEFAULT_PROJECT_VIEW_NAME }]);

            const detail = await backendClient.getInsightsView(seededId);
            expect(detail, `the seeded view ${seededId} must be readable by id`).not.toBeNull();
            // `system`, not a user: this is the field that separates the
            // project's server-side default from a view somebody made, and the
            // list read above returns the two in the same shape.
            expect(detail!.createdBy, 'the server authored the seeded view').toBe('system');
            // Not decoration: the project page's view picker filters on
            // `multi_project`, so a default stored as anything else exists and
            // is unreachable from the page it was seeded for.
            expect(detail!.type, 'the seeded view is the type the view picker lists').toBe(
              'multi_project',
            );
            expect(detail!.scope, 'the seeded view sits in the project-scoped collection').toBe(
              'insights',
            );
            expect(detail!.projectId, 'the seeded view belongs to the project it was seeded for')
              .toBe(project.id);
            return detail!;
          },
        );

        const dash = new ProjectDashboardsPage(page, project.id);

        await test.step('The page still opens on the read-only built-in template', async () => {
          await dash.goto();
          await dash.waitForReady();
          expect(dash.currentDashboardId(), 'the view a project resolves to by default').toBe(
            DEFAULT_PROJECT_VIEW_ID,
          );
          for (const section of DEFAULT_PROJECT_VIEW_SECTIONS) {
            await expect(
              dash.sectionTitle(section),
              `the template's "${section}" section rendered`,
            ).toBeVisible();
          }
          await expect(
            dash.addSectionControl,
            'the built-in template is read-only, so it offers no "Add section"',
          ).toBeHidden();
        });

        const templateKpis = await test.step(
          'The template resolves its stats cards to the seeded numbers',
          async () => {
            const values = await dash.kpiCardValues();
            // The positive control for the card-for-card comparison at the end.
            // Without it, "the seeded view reads what the template reads" would
            // be satisfied by both of them resolving nothing: five dashes agree
            // with five dashes whatever metric each card is pointing at.
            expect(values['Traces'], 'the Traces card counts the seeded traces').toBe(
              expectedCardValues['Traces'],
            );
            expect(values['Errors'], 'the Errors card counts the seeded failures').toBe(
              expectedCardValues['Errors'],
            );
            // The two latency cards read two different percentiles of six
            // different durations, so they must not agree — a p99 wired to the
            // p50 query is exactly the drift this spec cannot otherwise see.
            expect(
              values['Latency (p99)'],
              'p50 and p99 are different aggregates of the seeded durations',
            ).not.toBe(values['Latency (p50)']);
            // A real dollar amount rather than `-` or `<$0.01`: the shape is
            // pinned and not the figure, because the figure comes from the
            // shipped price table, which is another spec's subject.
            expect(values['Cost'], 'the Cost card reads a priced total').toMatch(/^\$\d/);
            return values;
          },
        );

        const templateRender = await test.step(
          "The template's own sections and widgets, as it draws them",
          async () => {
            const bySection = await dash.widgetTitlesBySection(DEFAULT_PROJECT_VIEW_SECTIONS);
            // Pinned against the template's declared shape as well as recorded,
            // so a template that had itself lost a widget is caught here rather
            // than quietly becoming the expectation the seeded view is compared
            // against.
            expect(
              DEFAULT_PROJECT_VIEW_SECTIONS.map((section) => bySection[section].length),
              "the template's widgets, section by section",
            ).toEqual([...DEFAULT_PROJECT_VIEW_WIDGET_COUNTS]);
            // The page total too: the per-section counts cannot tell whether a
            // thirteenth widget rendered somewhere else.
            await expect(
              dash.allWidgets,
              'the template renders its widgets and no others',
            ).toHaveCount(templateWidgetTotal);
            return bySection;
          },
        );

        await test.step('The stored seed carries that same dashboard, widget for widget', async () => {
          expect(
            seeded.sections.map((s) => s.title),
            "the template's sections, in the template's order",
          ).toEqual([...DEFAULT_PROJECT_VIEW_SECTIONS]);
          // Compared against what the page actually drew from `templates.ts`,
          // which is the drift this spec exists for: the stored config is the
          // backend's copy of the same twelve widgets, and the two files are
          // held together by nothing.
          expect(
            Object.fromEntries(seeded.sections.map((s) => [s.title, s.widgetTitles])),
            "the stored seed's widgets agree with the ones the template rendered",
          ).toEqual(templateRender);
          // The seed is the server's own template, so none of its ids may be the
          // front end's — a stored `template-section-N` would mean every seeded
          // project in the workspace shares section ids with every other.
          expect(
            seeded.sections.map((s) => s.id).filter((id) => id.startsWith('template-')),
            "the seeded view's ids are the server template's, not the front end's",
          ).toEqual([]);
        });

        await test.step('The picker offers the seeded view, and selecting it opens it', async () => {
          // Addressed as the stored row rather than by name: the seeded view is
          // listed under the same label as the template it reproduces, so the
          // label alone cannot say which of the two a click would take.
          await dash.openViewPicker(DEFAULT_PROJECT_VIEW_NAME);
          await dash.selectCustomView(DEFAULT_PROJECT_VIEW_NAME, seededId);
          expect(dash.currentDashboardId(), 'the page moved to the seeded view').toBe(seededId);
          // The proof that it moved at all. Everything below asserts the two
          // renders agree, which a page still showing the template would satisfy
          // perfectly — and the seeded view is editable where the template is
          // read-only.
          await expect(
            dash.addSectionControl,
            'the seeded view is a stored view, so it offers "Add section"',
          ).toBeVisible();
        });

        await test.step('…and it renders the template, section for section', async () => {
          for (const section of DEFAULT_PROJECT_VIEW_SECTIONS) {
            await expect(
              dash.sectionTitle(section),
              `the seeded view's "${section}" section rendered`,
            ).toBeVisible();
          }
          expect(
            await dash.widgetTitlesBySection(DEFAULT_PROJECT_VIEW_SECTIONS),
            "the seeded view's sections and widgets agree with the template's",
          ).toEqual(templateRender);
          await expect(
            dash.allWidgets,
            'the seeded view renders the template\'s widgets and no others',
          ).toHaveCount(templateWidgetTotal);
        });

        await test.step('…reading the same five numbers the template read', async () => {
          // The half `InsightsViewsResourceTest` cannot reach, and the reason
          // this spec is a UI test at all: a widget whose `metric` drifted
          // between the two template files still draws a card with a number in
          // it, and this is the only thing that would notice it is the wrong
          // number.
          expect(
            await dash.kpiCardValues(),
            "the seeded view's stats cards agree with the built-in template's, card for card",
          ).toEqual(templateKpis);
        });
      },
    );
  },
);
