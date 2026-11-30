import { expect } from '@playwright/test';
import { test as baseTest } from './environment-split-thread.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type SpanBatchSeed } from '../core/backend';

/** How long a just-written span batch may take to become queryable. */
const QUERYABLE_TIMEOUT_MS = 120_000;

/**
 * The role each seeded span plays in the two questions this fixture serves:
 * which spans the `trace` existence filter calls orphans, and what the trace
 * panel does when the trace was never received.
 *
 * - `orphanRoot`, `orphanDangling`, `orphanChild` all name a trace id that was
 *   never written. They are the `is_empty` answer, and the three distinct
 *   shapes the panel's tree builder has to place: no parent at all, a parent id
 *   that resolves to nothing, and an ordinary child of a span that is itself at
 *   the root.
 * - `tracedRoot` and `tracedChild` sit under a trace that WAS written in the
 *   same project — the `is_not_empty` half, and the panel spec's control.
 * - `crossProject` is the discriminator. Its trace exists, but in a DIFFERENT
 *   project. `SPAN_HAS_TRACE_DB` resolves the trace by workspace while bounding
 *   the inner lookup to the queried project's own spans, so this span must come
 *   back as a non-orphan; a build that narrowed the outer lookup to the project
 *   too would call it an orphan and still pass every single-project assertion.
 */
export type MissingTraceSpanRole =
  | 'orphanRoot'
  | 'orphanDangling'
  | 'orphanChild'
  | 'tracedRoot'
  | 'tracedChild'
  | 'crossProject';

export interface MissingTraceSpanRef {
  id: string;
  name: string;
  role: MissingTraceSpanRole;
  /** The id written as this span's parent; `null` for a span written with none. */
  parentSpanId: string | null;
}

export interface MissingTraceSpansRef {
  /**
   * The trace id the three orphan spans were logged under, which was never
   * written as a trace. `GET /v1/private/traces/{id}` answers 404 for it, and
   * the fixture asserts that before handing over — every `is_empty` assertion
   * and the whole panel spec are vacuous if the trace turns out to exist.
   */
  missingTraceId: string;
  /** The parent `orphanDangling` names, written nowhere at all. */
  phantomParentId: string;
  /** The trace that WAS written into the seeded project, with two spans under it. */
  tracedTraceId: string;
  tracedTraceName: string;
  /** The trace `crossProject`'s span names — written into `otherProject`. */
  crossProjectTraceId: string;
  /** The second project, holding only `crossProjectTraceId`. */
  otherProject: { id: string; name: string };
  spans: MissingTraceSpanRef[];
  /** Each span's name by role — what the tree node's `data-testid` is built from. */
  nameOf: Record<MissingTraceSpanRole, string>;
  /** Each span's id by role — what the table's `data-row-id` carries. */
  idOf: Record<MissingTraceSpanRole, string>;
  /** The spans whose trace was never written: the exact `trace is_empty` answer. */
  orphanIds: string[];
  /** The spans whose trace exists somewhere in the workspace: the exact complement. */
  tracedIds: string[];
  /** Every span the seeded project holds. */
  allIds: string[];
  /**
   * The `time_range` preset a spec must open the Logs page with.
   *
   * Stated rather than inherited: the value is persisted per project in
   * localStorage as well as carried in the URL, and it decides whether the read
   * is windowed at all — which in turn decides whether the trace lookup runs
   * with its id bounds on. Every span here is minted at the current instant, so
   * a preset running from UTC midnight six days back holds the whole seed at
   * any hour of the day.
   */
  timeRangePreset: string;
}

export interface MissingTraceSpansFixtures {
  missingTraceSpans: MissingTraceSpansRef;
}

/** The trace node the panel stands in for a trace it never received. */
export const MISSING_TRACE_NODE_NAME = 'Missing trace';

/** The chip opik#9865 pins on the Spans filter bar, by id and by rendered label. */
export const ORPHANS_CHIP_ID = 'orphans';
export const ORPHANS_CHIP_LABEL = 'Orphans (Missing trace)';

/**
 * The ids the Spans chip bar pins by default, in order
 * (`LOGS_DEFAULT_PINNED_CHIPS` in TracesSpansTab/constants.ts).
 *
 * Asserted whole rather than as "orphans is in there": the pinned set is also
 * what decides which chips a user sees without opening "All filters", so a
 * change that added the new chip by displacing an existing one is a different
 * answer and should fail.
 */
export const SPANS_DEFAULT_PINNED_CHIPS = [
  'type',
  'tags',
  'with_errors',
  'orphans',
  'metadata',
] as const;

export const test = baseTest.extend<MissingTraceSpansFixtures>({
  /**
   * Six spans in one fresh project, split three / three by whether their trace
   * exists anywhere in the workspace (opik#9865 · OPIK-8513).
   *
   * ```
   *   <missing trace id>         never written as a trace
   *   ├── orphanRoot             (no parent)
   *   │   └── orphanChild
   *   └── orphanDangling         (parent_span_id = an id never written)
   *
   *   tracedTrace                written, in THIS project
   *   ├── tracedRoot
   *   └── tracedChild
   *
   *   crossProject               trace written into `otherProject`
   * ```
   *
   * Why this shape:
   *
   *  - **The two halves are the same size and in one project.** The assertion
   *    is an exact id SET on both sides of the filter, read from the same
   *    project in the same breath — so a filter that leaked, or that answered
   *    the complement, fails on the ids rather than on a count the right and
   *    the wrong answer can share.
   *  - **`orphanChild` must stay nested.** "The orphan is at the trace root" is
   *    also true of a tree that collapsed every span to the root, which is the
   *    opposite defect; a real child one level down is what tells them apart.
   *  - **`crossProject` is in the project under test, not in a third one.** It
   *    has to be inside the very answer `is_empty` returns for it to constrain
   *    that answer at all.
   *
   * Every id is minted here, so the spec asserts on exact ids rather than on
   * what came back. `orphanDangling`'s parent is a freshly minted UUIDv7 rather
   * than a literal: `parent_span_id` is a UUID column, so a non-UUID would be
   * refused on write and the seed would fail instead of producing the row under
   * test.
   *
   * Seeded over REST, and the fixture then proves its own premise through the
   * API before any browser opens — see the assertions below.
   */
  missingTraceSpans: async (
    { backendClient, sdkClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    let otherProjectId: string | null = null;
    const tracesToDelete: string[] = [];

    try {
      const missingTraceId = uuid7();
      const phantomParentId = uuid7();
      const tracedTraceId = uuid7();
      const crossProjectTraceId = uuid7();
      const tracedTraceName = `${testNamespace}-traced`;

      const nameOf: Record<MissingTraceSpanRole, string> = {
        orphanRoot: `${testNamespace}-orphan-root`,
        orphanDangling: `${testNamespace}-orphan-dangling`,
        orphanChild: `${testNamespace}-orphan-child`,
        tracedRoot: `${testNamespace}-traced-root`,
        tracedChild: `${testNamespace}-traced-child`,
        crossProject: `${testNamespace}-cross-project`,
      };

      const orphanRootId = uuid7();
      const tracedRootId = uuid7();
      const plan: Array<{
        role: MissingTraceSpanRole;
        id: string;
        traceId: string;
        parentSpanId: string | null;
      }> = [
        // Ordered by the start times assigned below, which is the order the
        // panel's tree builder sorts siblings into: `orphanRoot` is therefore
        // the first node under the placeholder, which is what the panel spec's
        // arrow-key assertion walks to.
        { role: 'orphanRoot', id: orphanRootId, traceId: missingTraceId, parentSpanId: null },
        {
          role: 'orphanChild',
          id: uuid7(),
          traceId: missingTraceId,
          parentSpanId: orphanRootId,
        },
        {
          role: 'orphanDangling',
          id: uuid7(),
          traceId: missingTraceId,
          parentSpanId: phantomParentId,
        },
        { role: 'tracedRoot', id: tracedRootId, traceId: tracedTraceId, parentSpanId: null },
        {
          role: 'tracedChild',
          id: uuid7(),
          traceId: tracedTraceId,
          parentSpanId: tracedRootId,
        },
        {
          role: 'crossProject',
          id: uuid7(),
          traceId: crossProjectTraceId,
          parentSpanId: null,
        },
      ];

      const minted = [
        missingTraceId,
        phantomParentId,
        tracedTraceId,
        crossProjectTraceId,
        ...plan.map((span) => span.id),
      ];
      expect(
        new Set(minted).size,
        'every id the seed minted is distinct, the phantom parent included',
      ).toBe(minted.length);

      // Distinct, increasing start times so the tree builder's sort by
      // `start_time` is deterministic — the panel spec navigates the tree with
      // the arrow keys, which walks it in exactly that order.
      const base = new Date();
      const startOf = (index: number) => new Date(base.getTime() + index * 10);

      const otherProject = await sdkClient.python.createProject({
        name: `${testNamespace}-trace-home`,
      });
      otherProjectId = otherProject.id;

      await backendClient.createTracesBatch({
        projectName: otherProject.name,
        traces: [
          {
            id: crossProjectTraceId,
            name: `${testNamespace}-cross-project-trace`,
            input: { prompt: 'cross-project trace' },
            output: { answer: 'cross-project trace' },
            startTime: base,
            endTime: new Date(base.getTime() + 100),
          },
        ],
      });
      tracesToDelete.push(crossProjectTraceId);

      await backendClient.createTracesBatch({
        projectName: project.name,
        traces: [
          {
            id: tracedTraceId,
            name: tracedTraceName,
            input: { prompt: 'traced control' },
            output: { answer: 'traced control' },
            startTime: base,
            endTime: new Date(base.getTime() + 100),
          },
        ],
      });
      tracesToDelete.push(tracedTraceId);

      const spans: SpanBatchSeed[] = plan.map((span, index) => ({
        id: span.id,
        traceId: span.traceId,
        name: nameOf[span.role],
        type: 'general',
        ...(span.parentSpanId === null ? {} : { parentSpanId: span.parentSpanId }),
        // Written so the panel has something of the span's own to render with
        // the span selected, which is how "the panel still shows the span it
        // was opened on" is asserted.
        input: { prompt: `${nameOf[span.role]} in` },
        output: { answer: `${nameOf[span.role]} out` },
        startTime: startOf(index),
        endTime: new Date(startOf(index).getTime() + 5),
      }));

      await backendClient.createSpansBatch({ projectName: project.name, spans });

      await expect
        .poll(
          async () => (await backendClient.listProjectSpans({ projectId: project.id })).total,
          {
            message: 'every seeded span must be queryable before anything reads them',
            timeout: QUERYABLE_TIMEOUT_MS,
            intervals: [1_000, 2_000, 5_000],
          },
        )
        .toBe(plan.length);

      // ---- the fixture proves it can discriminate ----

      // The whole scenario rests on this trace NOT existing. If a write had
      // landed — or if the backend materialised a trace row from the spans that
      // name it — then every `is_empty` assertion and the entire panel spec
      // would pass against a build with no orphan handling at all.
      expect(
        await backendClient.getTrace(missingTraceId),
        'the trace the orphan spans name was never written, so the read 404s',
      ).toBeNull();

      // The control trace, polled: the REST write answers before the row is
      // queryable, so an immediate read-back legitimately misses.
      await expect
        .poll(async () => (await backendClient.getTrace(tracedTraceId))?.name ?? null, {
          message: 'the control trace in the seeded project is readable',
          timeout: QUERYABLE_TIMEOUT_MS,
          intervals: [1_000, 2_000, 5_000],
        })
        .toBe(tracedTraceName);

      // And the cross-project control really is cross-project: its trace
      // exists, and it lives in the OTHER project. Without this the span is
      // indistinguishable from one whose trace is in the project under test,
      // and the assertion that it reads as a non-orphan proves nothing about
      // the workspace-wide lookup.
      await expect
        .poll(async () => (await backendClient.getTrace(crossProjectTraceId))?.projectId ?? null, {
          message: "the cross-project span's trace is readable, in the other project",
          timeout: QUERYABLE_TIMEOUT_MS,
          intervals: [1_000, 2_000, 5_000],
        })
        .toBe(otherProject.id);
      expect(
        otherProject.id,
        'the other project really is a different project from the seeded one',
      ).not.toBe(project.id);

      // The orphan spans' parents as the server STORED them. A backend that
      // nulled a dangling parent would make `orphanDangling` an ordinary second
      // root and the panel's tree builder would never reach the branch under
      // test; one that lost `orphanChild`'s parent would flatten the tree the
      // depth map is asserted against.
      const underMissing = await backendClient.listSpansPage({
        projectId: project.id,
        traceId: missingTraceId,
      });
      expect(
        underMissing.spans.length,
        'the spans read returns as many rows as it counted',
      ).toBe(underMissing.total);
      expect(underMissing.total, 'three spans were logged under the missing trace').toBe(3);
      const byId = new Map(underMissing.spans.map((span) => [span.id, span]));
      const parentOf = (role: MissingTraceSpanRole) =>
        byId.get(plan.find((span) => span.role === role)!.id)?.parentSpanId ?? null;
      expect(parentOf('orphanRoot'), 'orphanRoot was written with no parent').toBeNull();
      expect(
        parentOf('orphanDangling'),
        "the server stored orphanDangling's unresolvable parent verbatim",
      ).toBe(phantomParentId);
      expect(parentOf('orphanChild'), 'orphanChild hangs off orphanRoot').toBe(orphanRootId);
      expect(
        byId.has(phantomParentId),
        'and the phantom parent really is absent from the loaded set',
      ).toBe(false);

      const idOf = Object.fromEntries(plan.map((span) => [span.role, span.id])) as Record<
        MissingTraceSpanRole,
        string
      >;
      const ref: MissingTraceSpansRef = {
        missingTraceId,
        phantomParentId,
        tracedTraceId,
        tracedTraceName,
        crossProjectTraceId,
        otherProject: { id: otherProject.id, name: otherProject.name },
        spans: plan.map((span) => ({
          id: span.id,
          name: nameOf[span.role],
          role: span.role,
          parentSpanId: span.parentSpanId,
        })),
        nameOf,
        idOf,
        orphanIds: [idOf.orphanRoot, idOf.orphanChild, idOf.orphanDangling],
        tracedIds: [idOf.tracedRoot, idOf.tracedChild, idOf.crossProject],
        allIds: plan.map((span) => span.id),
        timeRangePreset: 'past7days',
      };

      await testInfo.attach('opik.missingTraceSpans', {
        body: JSON.stringify({ projectId: project.id, projectName: project.name, ...ref }, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          // The two traces that exist. The three spans under the missing trace
          // id cannot be deleted at all: `SpanService.deleteByTraceIds` resolves
          // the owning project from the TRACE row, which is exactly what is not
          // there, and `DELETE /v1/private/spans/{id}` answers 501. They leave
          // with the project — which is deleted by the `project` fixture and
          // swept by run prefix in `global-teardown` — and no read outside it
          // can reach them in the meantime.
          if (tracesToDelete.length > 0) await backendClient.deleteTraces(tracesToDelete);
        } catch (err) {
          // Never rethrow from teardown: a cleanup failure must not replace the
          // test's own error.
          console.warn('[missingTraceSpans fixture] trace delete warning:', err);
        }
        if (otherProjectId !== null) {
          try {
            await backendClient.deleteProject(otherProjectId);
          } catch (err) {
            console.warn('[missingTraceSpans fixture] project delete warning:', err);
          }
        }
      }
    }
  },
});

export { expect } from './environment-split-thread.fixture';
