import { test, expect } from '@e2e/fixtures';
import { DEFAULT_PROJECT_VIEW_NAME } from '@e2e/pom/project-dashboards.page';
import type { BackendClient } from '@e2e/core/backend';

/**
 * `GET /v1/private/insights-views/pinned` seeds a project's "Project overview"
 * exactly once — including when its first callers arrive together — and never
 * recreates one that was deleted (opik#10253, OPIK-9552).
 *
 * This is a GET that WRITES. `findPinned` validates the project, then
 * `seedMissing` reads the `dashboard_seeds` table migration 000134 adds and
 * creates whatever seed key is not recorded there yet. So the endpoint's
 * idempotency is a uniqueness constraint in a table, and the failure it is
 * there to prevent is two concurrent first reads of the same project each
 * committing their own "Project overview": a user would then open the picker on
 * a project they had never edited and find two identical rows, one of which
 * nobody authored.
 *
 * ## Why this spec rather than the Java test
 *
 * `InsightsViewsResourceTest` covers the seeding hard, concurrency included,
 * and against the schema liquibase is about to create from the same changelog.
 * What it cannot cover is the one thing the manual list asks for: the endpoint
 * against a REAL deployed schema, where the migration has actually run and the
 * constraint is whatever the upgraded table has rather than whatever the test
 * container built. That is the half this spec adds, and it is why it is driven
 * against the deployment rather than seeded and read locally.
 *
 * ## Why it is not `pinned-project-overview-seed.spec.ts`
 *
 * That spec is about WHAT the seed contains — it renders the stored view beside
 * the built-in template and compares them widget for widget — and it reads
 * `/pinned` exactly once, from one caller. This one is about HOW MANY the
 * endpoint creates and about the delete being final, which that spec's single
 * read cannot see at all.
 *
 * ## API-level, deliberately
 *
 * No front end at 2.4.15 calls `/pinned` (`grep insights-views/pinned
 * apps/opik-frontend/src/` is empty), so there is no page that renders this
 * answer and no UI control that could drive it. Asserting the picker today
 * would also enshrine a known defect: a project that HAS been seeded shows two
 * identically-named "Project overview" rows, the built-in template and the
 * seeded copy, with no way to tell which is which. That needs a product
 * decision, not a test.
 */

/**
 * The views the project itself OWNS, as `{ id, name }`.
 *
 * `GET /v1/private/insights-views?project_id=X` also answers with every view
 * that belongs to no project (`project_id: null`), which on the shared staging
 * workspace includes whatever earlier runs left behind — nothing cascades to an
 * insights view and `global-teardown`'s prefix sweep does not know the
 * collection. Narrowing by `projectId` keeps the claim this spec is making
 * ("this project holds exactly these views") without also asserting that the
 * workspace is empty, which is not its subject. The scoping itself is asserted
 * below, on the seeded view's own `projectId`.
 */
async function ownViewIds(
  backendClient: BackendClient,
  projectId: string,
): Promise<string[]> {
  const views = await backendClient.listInsightsViews({ projectId });
  return views
    .filter((v) => v.projectId === projectId)
    .map((v) => v.id)
    .sort();
}

test.describe(
  'Project overview — seeded once per project, and a deleted one stays deleted',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    /** How many callers meet on a never-seeded project at the same instant. */
    const CONCURRENT_FIRST_READS = 10;

    /** Further reads after the first, to show the seed is not re-created per call. */
    const SEQUENTIAL_REPEAT_READS = 4;

    /** Reads after the default has been deleted, to show the delete is final. */
    const READS_AFTER_DELETE = 2;

    test(
      'ten concurrent first reads create one default, repeats create none, and deleting it is final',
      { tag: ['@cap:dashboards.create-dashboard'] },
      async ({ project, bystanderProjectView, registerInsightsViewCleanup, backendClient }) => {
        await test.step('The project owns nothing but the bystander', async () => {
          // The whole owned list rather than a search for the name: a project
          // that already held a "Project overview" would make every count below
          // an assertion about that one instead of about the seed.
          expect(
            await ownViewIds(backendClient, project.id),
            'a fresh project starts with only the view this test seeded as a bystander',
          ).toEqual([bystanderProjectView.id]);
        });

        const seededId = await test.step(
          `${CONCURRENT_FIRST_READS} concurrent first reads all answer the same one default`,
          async () => {
            // Fired together, not in sequence: sequential calls would be served
            // by the `findSeedKeys` read on every call after the first, which is
            // the branch the repeat step below covers. The race this step is
            // about is the one where every caller finds the table empty and
            // every caller then tries to write.
            const answers = await Promise.all(
              Array.from({ length: CONCURRENT_FIRST_READS }, () =>
                backendClient.getPinnedInsightsViews({ projectId: project.id }),
              ),
            );

            expect(
              answers.map((a) => a.defaults.map((v) => v.name)),
              `every one of the ${CONCURRENT_FIRST_READS} racing reads answers with exactly the ` +
                'one default — a caller that got none would have been served before the seed ' +
                'committed, and one that got two is the duplicate this endpoint must not create',
            ).toEqual(Array.from({ length: CONCURRENT_FIRST_READS }, () => [DEFAULT_PROJECT_VIEW_NAME]));
            // Asserted because the endpoint can return the same view under both
            // lists, and a client rendering the concatenation would show it
            // twice. Nothing was asked for by id here, so `pinned` has to be
            // empty.
            expect(
              answers.map((a) => a.pinned),
              'nothing was pinned by id, so nothing comes back pinned',
            ).toEqual(Array.from({ length: CONCURRENT_FIRST_READS }, () => []));

            const ids = [...new Set(answers.map((a) => a.defaults[0].id))];
            expect(
              ids,
              'and all of them name the SAME view — distinct ids here would mean two commits ' +
                'won the race and the project now holds two identical defaults',
            ).toHaveLength(1);
            return ids[0];
          },
        );
        // Registered the moment the id exists: that read was a write, nothing
        // cascades to an insights view, and the prefix sweep in global-teardown
        // neither knows the collection nor would match a name the server chose.
        registerInsightsViewCleanup(seededId);

        await test.step('…and the project holds exactly one more view than it did', async () => {
          expect(
            await ownViewIds(backendClient, project.id),
            `${CONCURRENT_FIRST_READS} racing reads created one view, and the bystander is ` +
              'still there beside it',
          ).toEqual([bystanderProjectView.id, seededId].sort());

          const detail = await backendClient.getInsightsView(seededId);
          expect(detail, `the seeded view ${seededId} must be readable by id`).not.toBeNull();
          // `system`, not a user. This is the field that separates the project's
          // server-side default from a view somebody made — and the one that
          // makes the delete below a deliberate removal of a DEFAULT rather than
          // of an ordinary view. What the seed CONTAINS is
          // pinned-project-overview-seed.spec.ts's subject, not this one's.
          expect(detail!.createdBy, 'the server authored it, not a user').toBe('system');
          expect(detail!.projectId, 'and it belongs to the project it was seeded for').toBe(
            project.id,
          );
        });

        await test.step(`${SEQUENTIAL_REPEAT_READS} further reads answer the same default and create nothing`, async () => {
          for (let i = 0; i < SEQUENTIAL_REPEAT_READS; i += 1) {
            const answer = await backendClient.getPinnedInsightsViews({ projectId: project.id });
            expect(
              answer.defaults.map((v) => v.id),
              `read ${i + 1} after the seed answers the view that already exists`,
            ).toEqual([seededId]);
          }
          // The count, not just the answer: an endpoint that created a view per
          // call and returned only the newest would satisfy every assertion
          // above it.
          expect(
            await ownViewIds(backendClient, project.id),
            'and the project still holds just those two views',
          ).toEqual([bystanderProjectView.id, seededId].sort());
        });

        await test.step('Deleting the default is final — further reads do not bring it back', async () => {
          await backendClient.deleteInsightsView(seededId);
          expect(
            await backendClient.getInsightsView(seededId),
            'the deleted default is gone by id',
          ).toBeNull();

          for (let i = 0; i < READS_AFTER_DELETE; i += 1) {
            const answer = await backendClient.getPinnedInsightsViews({ projectId: project.id });
            expect(
              { pinned: answer.pinned, defaults: answer.defaults },
              `read ${i + 1} after the delete reports no default rather than re-seeding one — ` +
                'the seed row records that this project was seeded, so a second "Project ' +
                'overview" must never appear',
            ).toEqual({ pinned: [], defaults: [] });
          }

          // The bystander. Without it, "the project reports no default" would be
          // satisfied just as well by a delete that had taken the whole project's
          // views with it, and by a `/pinned` that answers nothing because it
          // can no longer see the project at all.
          expect(
            await ownViewIds(backendClient, project.id),
            'and the view this test never touched survived the delete',
          ).toEqual([bystanderProjectView.id]);
          expect(
            (await backendClient.getInsightsView(bystanderProjectView.id))?.id,
            'readable by its own id too, so the survivor is the bystander itself',
          ).toBe(bystanderProjectView.id);
        });
      },
    );
  },
);
