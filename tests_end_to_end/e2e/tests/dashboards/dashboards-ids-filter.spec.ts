import {
  test,
  expect,
  IDS_FILTER_DASHBOARD_COUNT,
  IDS_FILTER_VIEW_COUNT,
} from '@e2e/fixtures';
import { uuid7, type BackendFilter } from '@e2e/core/backend';

/**
 * The `ids` filter on the two dashboard collections (opik#10201, OPIK-9552).
 *
 * `GET /v1/private/dashboards` and `GET /v1/private/insights-views` gained a
 * parameter that narrows the list to an explicit set of ids — `dashboard_ids`
 * on the first, `insights_view_ids` on the second — threaded into the query
 * path both collections already shared.
 *
 * The failure worth catching is not a 500. It is the filter being accepted and
 * then NOT applied: a list read that answers with the whole workspace looks
 * entirely healthy to a caller that only checks that the rows it asked for are
 * present. So every assertion below is on the whole answer — the envelope's
 * `total` and the full id list — and the two negative branches are asserted as
 * refusals (400) rather than as "returned nothing", because an unfiltered list
 * and a refusal are the two opposite ways this can go wrong.
 *
 * API-level, with no page opened, for two reasons that are facts about 2.4.11
 * rather than convenience: the front end does not send either parameter at this
 * version — no UI control exists to drive — and the pinned generated SDK client
 * has no field for it, so the call can only be made as a REST read. The
 * capability tag is `list-dashboards`, whose taxonomy note scopes its existing
 * coverage to the Description-column filter and records the other operators as
 * uncovered; this extends that key rather than claiming a new surface.
 */
test.describe('Dashboards list — ids filter', { tag: ['@t2-cuj', '@area:dashboards'] }, () => {
  /** The documented maximum the backend accepts, asserted at and over the boundary. */
  const IDS_CAP = 100;

  /** Ids of entities that do not exist — well-formed, so only the filter can reject them. */
  const syntheticIds = (count: number): string[] =>
    Array.from({ length: count }, () => uuid7());

  const descriptionContains = (value: string): BackendFilter[] => [
    { field: 'description', type: 'string', operator: 'contains', value },
  ];

  test(
    'dashboard_ids returns exactly the dashboards it names',
    { tag: ['@cap:dashboards.list-dashboards'] },
    async ({ backendClient, idsFilterDashboards, testNamespace }) => {
      const { all, requested } = idsFilterDashboards;
      const requestedIds = requested.map((d) => d.id).sort();

      await test.step('The filter returns the two named dashboards and nothing else', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: JSON.stringify(requested.map((d) => d.id)),
        });

        expect(res.status, `the ids filter is accepted: ${res.message}`).toBe(200);
        // Workspace-wide read, deliberately unscoped by name: `total` is the
        // field that moves if the filter was dropped, and the three seeded
        // dashboards the filter did not name are the rows that would show up.
        expect(
          res.total,
          'the envelope counts only the named dashboards — a total above this is the filter ' +
            'having been accepted and then not applied',
        ).toBe(requested.length);
        expect([...res.ids].sort(), 'and the rows are exactly the ones named').toEqual(requestedIds);
      });

      await test.step('An empty ids array returns nothing, not the whole workspace', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: '[]',
        });

        expect(res.status, `an empty array is a filter, not a syntax error: ${res.message}`).toBe(
          200,
        );
        expect(
          res.total,
          'an empty ids array names no dashboard, so it must answer none — falling back to the ' +
            'unfiltered workspace is the shape this whole spec exists to catch',
        ).toBe(0);
        expect(res.ids, 'and no rows come back with it').toEqual([]);
      });

      await test.step('Without the parameter the same read still sees all five', async () => {
        // The control for the empty-array branch above: "nothing came back"
        // only means the filter applied if the collection was not empty to
        // begin with. Scoped by name because the workspace is shared.
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          name: testNamespace,
        });

        expect(res.status, `the name-scoped read is accepted: ${res.message}`).toBe(200);
        expect(
          res.total,
          'all five seeded dashboards are still there — without this the empty-array answer ' +
            'above would also be satisfied by a collection that had nothing in it',
        ).toBe(IDS_FILTER_DASHBOARD_COUNT);
        expect([...res.ids].sort(), 'and they are this run’s own five').toEqual(
          [...all.map((d) => d.id)].sort(),
        );
      });
    },
  );

  test(
    'dashboard_ids is ANDed with the other list filters',
    { tag: ['@cap:dashboards.list-dashboards'] },
    async ({ backendClient, idsFilterDashboards }) => {
      const { requested, excluded } = idsFilterDashboards;
      const idsParam = JSON.stringify(requested.map((d) => d.id));

      await test.step('The name filter alone matches exactly the excluded dashboard', async () => {
        // Proves the operand discriminates. Without this, the two zeroes below
        // would also be satisfied by a name filter that matched nothing at all.
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          name: excluded.name,
        });

        expect(res.status, `the name filter is accepted: ${res.message}`).toBe(200);
        expect(res.total, 'the name picks out one dashboard').toBe(1);
        expect(
          res.ids,
          'and it is the excluded one — the name operand has to discriminate on its own, or ' +
            'the two zeroes below prove nothing about the AND',
        ).toEqual([excluded.id]);
      });

      await test.step('ids AND a name belonging to another dashboard returns nothing', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam,
          name: excluded.name,
        });

        expect(res.status, `the combined read is accepted: ${res.message}`).toBe(200);
        // ORed, this would answer 3: the two ids plus the name match.
        expect(
          res.total,
          'the two operands intersect to nothing — an answer of 3 would mean they were ORed',
        ).toBe(0);
        expect(res.ids, 'and no rows come back').toEqual([]);
      });

      await test.step('The description filter alone matches exactly the excluded dashboard', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          filters: descriptionContains(excluded.description),
        });

        expect(res.status, `the description filter is accepted: ${res.message}`).toBe(200);
        expect(res.total, 'the description picks out one dashboard').toBe(1);
        expect(
          res.ids,
          'and it is the excluded one — the same discriminating control, for the description ' +
            'operand this time',
        ).toEqual([excluded.id]);
      });

      await test.step('ids AND a description belonging to another dashboard returns nothing', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam,
          filters: descriptionContains(excluded.description),
        });

        expect(res.status, `the combined read is accepted: ${res.message}`).toBe(200);
        expect(
          res.total,
          'ids AND description intersect to nothing — an answer of 3 would mean they were ORed',
        ).toBe(0);
        expect(res.ids, 'and no rows come back').toEqual([]);
      });
    },
  );

  test(
    'dashboard_ids is refused rather than ignored when it is over the cap or malformed',
    { tag: ['@cap:dashboards.list-dashboards'] },
    async ({ backendClient, idsFilterDashboards }) => {
      const realIds = idsFilterDashboards.all.slice(0, 3).map((d) => d.id);

      await test.step(`${IDS_CAP + 1} ids are refused, naming the cap`, async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: JSON.stringify([...realIds, ...syntheticIds(IDS_CAP + 1 - realIds.length)]),
        });

        expect(
          res.status,
          `one id over the cap must be refused rather than silently truncated or ignored ` +
            `(answer: ${res.message})`,
        ).toBe(400);
        expect(res.message, 'the refusal names the cap a caller has to stay under').toMatch(
          new RegExp(`at most '?${IDS_CAP}'?`),
        );
        expect(res.message, 'and how many were sent, so the caller can see the overshoot').toContain(
          String(IDS_CAP + 1),
        );
      });

      await test.step(`Exactly ${IDS_CAP} ids are served, so the cap is a maximum and not an exclusive bound`, async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: JSON.stringify([...realIds, ...syntheticIds(IDS_CAP - realIds.length)]),
        });

        expect(res.status, `the boundary itself is served: ${res.message}`).toBe(200);
        // The 97 synthetic ids name nothing, so a full page would mean the
        // filter was discarded once the list got long.
        expect(
          res.total,
          'only the three real ids resolve — a full page here would mean the filter was ' +
            'discarded once the list got long',
        ).toBe(realIds.length);
        expect([...res.ids].sort(), 'and they are the three that exist').toEqual(
          [...realIds].sort(),
        );
      });

      await test.step('A value that is not JSON is refused, not treated as no filter', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: 'not-json',
        });

        expect(
          res.status,
          `an unparseable ids value must be refused — a 200 here would list the whole ` +
            `workspace to a caller who asked for a subset (answer: ${res.message})`,
        ).toBe(400);
        expect(res.message, 'and say the parameter is what was wrong').toMatch(
          /invalid query param/i,
        );
      });

      await test.step('A JSON array of non-ids is refused, not treated as no filter', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: '["nope"]',
        });

        expect(
          res.status,
          `well-formed JSON holding something that is not an id must be refused too, for the ` +
            `same reason (answer: ${res.message})`,
        ).toBe(400);
        expect(res.message, 'and say the parameter is what was wrong').toMatch(
          /invalid query param/i,
        );
      });
    },
  );

  test(
    'insights_view_ids returns exactly the insights views it names',
    { tag: ['@cap:dashboards.list-dashboards'] },
    async ({ backendClient, idsFilterViews, testNamespace }) => {
      const { all, requested } = idsFilterViews;

      await test.step('The filter returns the two named views and nothing else', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: JSON.stringify(requested.map((v) => v.id)),
        });

        expect(res.status, `the ids filter is accepted: ${res.message}`).toBe(200);
        expect(
          res.total,
          'the envelope counts only the named views — a total above this is the filter having ' +
            'been accepted and then not applied',
        ).toBe(requested.length);
        expect([...res.ids].sort(), 'and the rows are exactly the ones named').toEqual(
          [...requested.map((v) => v.id)].sort(),
        );
      });

      await test.step('An empty ids array returns nothing, not the whole collection', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: '[]',
        });

        expect(res.status, `an empty array is a filter, not a syntax error: ${res.message}`).toBe(
          200,
        );
        expect(
          res.total,
          'an empty ids array names no view, so it must answer none rather than falling back ' +
            'to the unfiltered collection',
        ).toBe(0);
        expect(res.ids, 'and no rows come back with it').toEqual([]);
      });

      await test.step('Without the parameter the same read still sees all three', async () => {
        // Scoped by name, not by project: a project-scoped read on this
        // collection also returns views carrying no project of their own, so
        // its count is not this run's to predict. The fixture asserts the
        // three really are attached to the project.
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          name: testNamespace,
        });

        expect(res.status, `the name-scoped read is accepted: ${res.message}`).toBe(200);
        expect(
          res.total,
          'all three seeded views are still there — without this the empty-array answer above ' +
            'would also be satisfied by a collection that had nothing in it',
        ).toBe(IDS_FILTER_VIEW_COUNT);
        expect([...res.ids].sort(), 'and they are this run’s own three').toEqual(
          [...all.map((v) => v.id)].sort(),
        );
      });
    },
  );

  test(
    'insights_view_ids is refused rather than ignored when it is over the cap or malformed',
    { tag: ['@cap:dashboards.list-dashboards'] },
    async ({ backendClient, idsFilterViews }) => {
      const realIds = idsFilterViews.all.map((v) => v.id);

      await test.step(`${IDS_CAP + 1} ids are refused, naming the cap`, async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: JSON.stringify([...realIds, ...syntheticIds(IDS_CAP + 1 - realIds.length)]),
        });

        expect(
          res.status,
          `one id over the cap must be refused rather than silently truncated or ignored ` +
            `(answer: ${res.message})`,
        ).toBe(400);
        expect(res.message, 'the refusal names the cap a caller has to stay under').toMatch(
          new RegExp(`at most '?${IDS_CAP}'?`),
        );
        expect(res.message, 'and how many were sent, so the caller can see the overshoot').toContain(
          String(IDS_CAP + 1),
        );
      });

      await test.step(`Exactly ${IDS_CAP} ids are served`, async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: JSON.stringify([...realIds, ...syntheticIds(IDS_CAP - realIds.length)]),
        });

        expect(res.status, `the boundary itself is served: ${res.message}`).toBe(200);
        expect(
          res.total,
          'only the real ids resolve — a full page here would mean the filter was discarded ' +
            'once the list got long',
        ).toBe(realIds.length);
        expect([...res.ids].sort(), 'and they are the ones that exist').toEqual(
          [...realIds].sort(),
        );
      });

      await test.step('A value that is not JSON is refused, not treated as no filter', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: 'not-json',
        });

        expect(
          res.status,
          `an unparseable ids value must be refused — a 200 here would list the whole ` +
            `collection to a caller who asked for a subset (answer: ${res.message})`,
        ).toBe(400);
        expect(res.message, 'and say the parameter is what was wrong').toMatch(
          /invalid query param/i,
        );
      });

      await test.step('A JSON array of non-ids is refused, not treated as no filter', async () => {
        const res = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: '["nope"]',
        });

        expect(
          res.status,
          `well-formed JSON holding something that is not an id must be refused too, for the ` +
            `same reason (answer: ${res.message})`,
        ).toBe(400);
        expect(res.message, 'and say the parameter is what was wrong').toMatch(
          /invalid query param/i,
        );
      });
    },
  );

  test(
    'each collection ignores the other collection ids',
    { tag: ['@cap:dashboards.list-dashboards'] },
    async ({ backendClient, idsFilterDashboards, idsFilterViews }) => {
      const dashboard = idsFilterDashboards.requested[0];
      const view = idsFilterViews.requested[0];

      // The two collections share a query path, which is what makes an id from
      // one leaking into the other plausible at all. Each direction is asserted
      // with its own positive control in the SAME step: a zero on its own would
      // be satisfied by an id that simply does not resolve anywhere.
      await test.step('A dashboard id resolves on /dashboards and nowhere in insights-views', async () => {
        const own = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: JSON.stringify([dashboard.id]),
        });
        expect(own.status, `the dashboards read is accepted: ${own.message}`).toBe(200);
        expect(
          own.total,
          'the positive control: this id does resolve somewhere, so the zero below cannot be ' +
            'an id that simply names nothing',
        ).toBe(1);
        expect(own.ids, 'and it resolves to itself').toEqual([dashboard.id]);

        const crossed = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: JSON.stringify([dashboard.id]),
        });
        expect(crossed.status, `the crossed read is accepted: ${crossed.message}`).toBe(200);
        expect(
          crossed.total,
          'a dashboard id must not resolve in insights-views — the two collections share one ' +
            'query path, which is what makes a leak between them possible at all',
        ).toBe(0);
        expect(crossed.ids, 'and no view comes back for it').toEqual([]);
      });

      await test.step('An insights-view id resolves on /insights-views and nowhere in dashboards', async () => {
        const own = await backendClient.findDashboardFamilyByIds({
          collection: 'insights-views',
          idsParam: JSON.stringify([view.id]),
        });
        expect(own.status, `the insights-views read is accepted: ${own.message}`).toBe(200);
        expect(
          own.total,
          'the positive control for the other direction: this id does resolve somewhere',
        ).toBe(1);
        expect(own.ids, 'and it resolves to itself').toEqual([view.id]);

        const crossed = await backendClient.findDashboardFamilyByIds({
          collection: 'dashboards',
          idsParam: JSON.stringify([view.id]),
        });
        expect(crossed.status, `the crossed read is accepted: ${crossed.message}`).toBe(200);
        expect(
          crossed.total,
          'and an insights-view id must not resolve in the workspace dashboards list either',
        ).toBe(0);
        expect(crossed.ids, 'and no dashboard comes back for it').toEqual([]);
      });
    },
  );
});
