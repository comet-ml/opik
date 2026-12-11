import { test, expect } from '@e2e/fixtures';
import { uuid7 } from '@e2e/core/backend';

/**
 * The 400 a bad `ids` list earns names the parameter it was sent as — on BOTH
 * dashboard collections, each its own (opik#10253, OPIK-9552).
 *
 * `ParamsValidator.getIds(String, int)` lost its old two-argument signature in
 * a feature PR, so every caller now has to pass the parameter's own name and
 * the two PRE-EXISTING list endpoints changed their error text as a side
 * effect: where `GET /v1/private/dashboards?dashboard_ids=nope` and
 * `GET /v1/private/insights-views?insights_view_ids=nope` both used to answer
 * "Invalid query param ids 'nope'", they now name `dashboard_ids` and
 * `insights_view_ids` respectively. The same applies to the over-the-cap
 * refusal.
 *
 * ## Why this is not the sibling spec
 *
 * `dashboards-ids-filter.spec.ts` drives the same two refusal branches, but it
 * is about the FILTER: it asserts the status is 400 rather than a silent
 * unfiltered 200, and matches the text only loosely (`/invalid query param/i`,
 * `at most '?100'?`). A build that reverted both endpoints to the generic
 * two-argument helper would answer 400 with "Invalid query param ids 'nope'"
 * and pass it unchanged. The message text is what a client matching on it
 * breaks against, and `InsightsViewsResourceTest.namesIdsParam` asserts it for
 * the NEW `/pinned` endpoint only — the two older endpoints' wording is
 * asserted nowhere.
 *
 * So every assertion here is on the whole message, by equality rather than by
 * containment, plus the negative half: the answer must not name the OTHER
 * collection's parameter, which is how a shared query path ends up reporting
 * one endpoint's error under the other's name.
 *
 * ## Deterministic and seedless
 *
 * Nothing is created. Every probe is a refusal or a count, so the answers do
 * not depend on what the shared workspace holds — the two served cases assert
 * `total: 0` over ids that cannot exist rather than over a seeded population.
 *
 * API-level, with no page opened, for the reason the sibling records: no front
 * end at 2.4.15 sends either parameter, so there is no UI control to drive, and
 * the error text is a REST contract rather than something the app renders. The
 * capability tag is `list-dashboards`, whose note already scopes its UI half to
 * the Description-column filter.
 */
test.describe(
  'Dashboards list — the ids refusal names its own query param',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    /** The documented maximum, asserted at the boundary and one over it. */
    const IDS_CAP = 100;

    /**
     * The two collections, each with the parameter it must name and the one it
     * must NOT: they share a query path and a validator, which is what makes
     * reporting the wrong name possible at all.
     */
    const COLLECTIONS = [
      {
        collection: 'dashboards' as const,
        ownParam: 'dashboard_ids',
        otherParam: 'insights_view_ids',
      },
      {
        collection: 'insights-views' as const,
        ownParam: 'insights_view_ids',
        otherParam: 'dashboard_ids',
      },
    ];

    /** Well-formed ids that name nothing, so only the filter can answer for them. */
    const syntheticIds = (count: number): string[] =>
      Array.from({ length: count }, () => uuid7());

    for (const { collection, ownParam, otherParam } of COLLECTIONS) {
      test(
        `GET /v1/private/${collection} names ${ownParam} in both of its 400s`,
        { tag: ['@cap:dashboards.list-dashboards'] },
        async ({ backendClient }) => {
          await test.step('A value that is not JSON is refused, naming the parameter and echoing it', async () => {
            const res = await backendClient.findDashboardFamilyByIds({
              collection,
              idsParam: 'nope',
            });

            expect(res.status, `an unparseable ids value is refused: ${res.message}`).toBe(400);
            // By equality: the defect this spec exists for is a message that is
            // still a 400 and still mentions "query param" while naming the
            // wrong parameter, which every containment match accepts.
            expect(
              res.message,
              `the refusal names ${ownParam}, not the generic "ids" the shared validator ` +
                'defaults to — a client matching on this text breaks quietly otherwise',
            ).toBe(`Invalid query param ${ownParam} 'nope'`);
            expect(
              res.message,
              `and it must not name ${otherParam}: the two collections share one query path ` +
                'and one validator, so reporting the other one is the plausible way to be wrong',
            ).not.toContain(otherParam);
          });

          await test.step('A JSON array holding something that is not an id is refused the same way', async () => {
            // The other branch into the same message: the value parses as JSON
            // and fails on the UUID conversion, which is a different throw site
            // in `ParamsValidator` and could carry a different name.
            const idsParam = '["not-a-uuid"]';
            const res = await backendClient.findDashboardFamilyByIds({ collection, idsParam });

            expect(res.status, `a non-id inside valid JSON is refused: ${res.message}`).toBe(400);
            expect(
              res.message,
              'the second throw site in the validator names the same parameter',
            ).toBe(`Invalid query param ${ownParam} '${idsParam}'`);
            expect(res.message, `and still not ${otherParam}`).not.toContain(otherParam);
          });

          await test.step(`${IDS_CAP + 1} ids are refused, naming the parameter, the cap and the overshoot`, async () => {
            const res = await backendClient.findDashboardFamilyByIds({
              collection,
              // Distinct ids: the validator collects them into a Set before
              // measuring, so duplicates would be counted once and the
              // "got '101'" half of the message would be about a shorter list.
              idsParam: JSON.stringify(syntheticIds(IDS_CAP + 1)),
            });

            expect(res.status, `one id over the cap is refused: ${res.message}`).toBe(400);
            expect(
              res.message,
              'the over-the-cap refusal is the second message the signature change moved, and ' +
                'it names the parameter, the limit and how many arrived',
            ).toBe(`Query param ${ownParam} accepts at most '${IDS_CAP}' ids, got '${IDS_CAP + 1}'`);
            expect(res.message, `and not ${otherParam}`).not.toContain(otherParam);
          });

          await test.step(`Exactly ${IDS_CAP} ids are served, so the cap is a maximum`, async () => {
            // The control for the refusal above: without it, "101 is refused"
            // would be satisfied by a validator that refused every list.
            const res = await backendClient.findDashboardFamilyByIds({
              collection,
              idsParam: JSON.stringify(syntheticIds(IDS_CAP)),
            });

            expect(res.status, `the boundary itself is served: ${res.message}`).toBe(200);
            expect(
              res.total,
              'and the filter really applied — a hundred ids that name nothing must answer ' +
                'nothing, not the whole collection',
            ).toBe(0);
            expect(res.ids, 'so no rows come back').toEqual([]);
          });

          await test.step('An empty array is a filter, not a syntax error', async () => {
            const res = await backendClient.findDashboardFamilyByIds({
              collection,
              idsParam: '[]',
            });

            expect(res.status, `an empty array is accepted: ${res.message}`).toBe(200);
            expect(res.total, 'an empty ids array names nothing, so it answers nothing').toBe(0);
          });
        },
      );
    }
  },
);
