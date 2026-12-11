import { expect } from '@playwright/test';
import { test as baseTest } from './auto-created-environments.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';

/**
 * What one observation held in memory at the end of its tracked function, in
 * the estate's own casing.
 *
 * `isCallerList` is identity, not equality: post-fix a copy of the shared list
 * compares equal to it, so only identity distinguishes the fixed build from the
 * broken one.
 */
export interface ObservationMemoryState {
  fileNames: string[];
  isCallerList: boolean;
}

/** One file the bridge builds an `opik.Attachment` from. */
export interface ReusedAttachmentFile {
  fileName: string;
  contentType: string;
  text: string;
}

/**
 * The two files the caller's reused list holds.
 *
 * Two rather than one so "the list did not grow" is a claim about a list that
 * had something in it to begin with, and so the leaked file below is
 * distinguishable from the ones that belong everywhere.
 */
export const SHARED_FILES: ReusedAttachmentFile[] = [
  { fileName: 'shared-alpha.txt', contentType: 'text/plain', text: 'alpha, attached by the caller' },
  { fileName: 'shared-beta.txt', contentType: 'text/plain', text: 'beta, attached by the caller' },
];

/**
 * The file handed to span A's SECOND update, in a list of its own.
 *
 * Named for the only observation it belongs to, because that name is what a
 * failure message reads: pre-opik#10161 `_update_attachments` `extend()`ed it
 * into the caller's shared list, so it ended up on the trace and on span B —
 * two observations whose code never mentions it.
 */
export const SPAN_A_ONLY_FILE: ReusedAttachmentFile = {
  fileName: 'span-a-only-gamma.txt',
  contentType: 'text/plain',
  text: 'gamma, attached to span A and to nothing else',
};

/** One observation, as the bridge saw it and as the backend stored it. */
export interface ReusedAttachmentObservation {
  /** `trace` entities and `span` entities are listed through different query parameters. */
  entityType: 'trace' | 'span';
  entityId: string;
  /** The tracked function's name — how the span tree and the Logs table address it. */
  name: string;
  /** What the SDK held in memory when the tracked function returned. */
  inMemory: ObservationMemoryState;
  /** The file names `GET /v1/private/attachment/list` settled on, sorted. */
  storedFileNames: string[];
  /** The file names this observation SHOULD carry on a fixed build, sorted. */
  expectedFileNames: string[];
}

export interface ReusedAttachmentListRef {
  projectId: string;
  projectName: string;
  traceId: string;
  /** The trace, span A and span B, in the order the bridge drove them. */
  observations: ReusedAttachmentObservation[];
  /** The caller's shared list after every update — pre-fix it had grown. */
  callerSharedFileNames: string[];
  /** The caller's one-shot list after every update; the control. */
  callerExtraFileNames: string[];
}

export interface ReusedAttachmentListFixtures {
  reusedAttachmentList: ReusedAttachmentListRef;
}

/** How long the attachment rows may take to become listable after the flush. */
const VISIBLE_TIMEOUT_MS = 120_000;

/**
 * How long every entity's attachment list must STAY the same before it is read
 * as final.
 *
 * `expect.poll` succeeds on its first matching read, so without this a run where
 * a leaked file arrived a second late would be read as a clean one: the count
 * passes through the expected number on its way up. The wait is on the UNION of
 * the three lists rather than on each separately, so a late row anywhere resets
 * the answer for all of them.
 */
const QUIET_MS = 10_000;

/**
 * One trace and two sibling spans fed from a single reused `Attachment` list,
 * for opik#10161 (issue 10160).
 *
 * ## Why the fixture does the driving
 *
 * Unlike `autoCreatedEnvironments`, the write here is not the thing being
 * measured — the *consequences* are, and all of them are readable after the
 * fact: what the caller's lists hold, what each observation held in memory, and
 * which files the backend stored against each entity. So the arrangement lives
 * here and in the bridge route, stated once, rather than being rebuilt in each
 * test body where the two copies could drift — the order is load-bearing and a
 * spec that got it wrong would still look as though it proved something.
 *
 * This is test-scoped, so the API test and the UI test each drive their own
 * seed into their own project. That is deliberate: three observation writes and
 * three small uploads is a cheap seed, and sharing one would couple the two
 * tests' outcomes for no assertion either of them needs.
 *
 * ## What it deliberately does NOT assert
 *
 * Nothing here checks a file name against `expectedFileNames`. Those are the
 * subject: a fixture that waited for span B to settle on exactly two files would
 * turn the pre-fix leak into a setup timeout, which reads as the environment
 * being broken rather than as the defect it is. The premises it does assert are
 * mechanical — the bridge answered with three distinct ids, and every entity's
 * attachment list is non-empty and has stopped changing — so a seed that never
 * landed cannot be mistaken for a clean merge.
 */
export const test = baseTest.extend<ReusedAttachmentListFixtures>({
  reusedAttachmentList: async (
    { backendClient, sdkClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const traceName = `${testNamespace}-root`;
    const spanAName = `${testNamespace}-span-a`;
    const spanBName = `${testNamespace}-span-b`;

    const toSeed = (file: ReusedAttachmentFile) => ({
      file_name: file.fileName,
      content_type: file.contentType,
      text: file.text,
    });

    const driven = await sdkClient.python.reusedAttachmentList({
      project_name: project.name,
      trace_name: traceName,
      span_a_name: spanAName,
      span_b_name: spanBName,
      shared_files: SHARED_FILES.map(toSeed),
      extra_files: [toSeed(SPAN_A_ONLY_FILE)],
    });

    const sorted = (names: string[]) => [...names].sort();
    const sharedNames = SHARED_FILES.map((f) => f.fileName);
    const toMemoryState = (state: {
      file_names: string[];
      is_caller_list: boolean;
    }): ObservationMemoryState => ({
      fileNames: state.file_names,
      isCallerList: state.is_caller_list,
    });

    const planned: Array<Omit<ReusedAttachmentObservation, 'storedFileNames'>> = [
      {
        entityType: 'trace',
        entityId: driven.trace_id,
        name: traceName,
        inMemory: toMemoryState(driven.trace_state),
        // Handed the shared list once, before span A touched it. The leaked file
        // must never reach it.
        expectedFileNames: sorted(sharedNames),
      },
      {
        entityType: 'span',
        entityId: driven.span_a_id,
        name: spanAName,
        inMemory: toMemoryState(driven.span_a_state),
        // The control, and the reason this spec cannot pass against a build that
        // simply stopped merging: span A is updated twice, so all three files
        // belong to it on a fixed build AND on the broken one.
        expectedFileNames: sorted([...sharedNames, SPAN_A_ONLY_FILE.fileName]),
      },
      {
        entityType: 'span',
        entityId: driven.span_b_id,
        name: spanBName,
        inMemory: toMemoryState(driven.span_b_state),
        // Handed the shared list once, after span A's second update. Pre-fix
        // this is the observation that silently gained a sibling's file.
        expectedFileNames: sorted(sharedNames),
      },
    ];

    const readAll = async (): Promise<string[][]> =>
      Promise.all(
        planned.map(async (observation) => {
          const listed = await backendClient.listAttachments({
            projectId: project.id,
            entityType: observation.entityType,
            entityId: observation.entityId,
          });
          return sorted(listed.map((a) => a.fileName));
        }),
      );

    try {
      // ---- premises ----
      //
      // Inside the try, not before it: the bridge above has already written the
      // trace, both spans and three attachment uploads by the time it answers,
      // and nothing cascades to them — `deleteProject` does not reach traces and
      // `global-teardown`'s prefix sweep knows nothing about them either. A
      // premise that failed, or a settle poll that timed out, would otherwise
      // leave all of it in the workspace for good.
      expect(
        new Set([driven.trace_id, driven.span_a_id, driven.span_b_id]).size,
        'the bridge reported three distinct ids — one trace and two spans',
      ).toBe(3);

      // Every entity carries something, and the same something a quiet period
      // later. Two reads `QUIET_MS` apart agreeing is the settling condition: a
      // single read that happened to match would also match on a build where a
      // leaked row was still in flight, and "the row never arrived" is exactly
      // what the tests below conclude from an absent file name.
      //
      // Deliberately not a count — the counts are the subject.
      let previous: string | null = null;
      let settled: string[][] = [];
      await expect
        .poll(
          async () => {
            settled = await readAll();
            const current = JSON.stringify(settled);
            const stable =
              previous === current && settled.every((names) => names.length > 0);
            previous = current;
            return stable;
          },
          {
            message:
              'the trace and both spans each list at least one attachment, and the same set ' +
              `after ${QUIET_MS}ms — so a row still in flight is not read as a row that never existed`,
            timeout: VISIBLE_TIMEOUT_MS,
            intervals: [QUIET_MS],
          },
        )
        .toBe(true);

      const ref: ReusedAttachmentListRef = {
        projectId: project.id,
        projectName: project.name,
        traceId: driven.trace_id,
        observations: planned.map((observation, index) => ({
          ...observation,
          storedFileNames: settled[index],
        })),
        callerSharedFileNames: driven.shared_file_names,
        callerExtraFileNames: driven.extra_file_names,
      };

      await testInfo.attach('opik.reusedAttachmentList', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        // The attachments first, by the names this fixture seeded, then the
        // trace. Deleting the trace cascades to its spans and their attachments,
        // but the delete is swallow-and-warn and a trace delete that failed
        // would leave the objects behind for good — and the project delete the
        // `project` fixture runs next does not reach traces at all. Names, not a
        // sweep: a build that leaked gamma onto the trace must still have it
        // cleaned up, so every name the seed could have produced is asked for.
        //
        // Driven off `planned` rather than the ref built inside the try, so the
        // cleanup still runs when a premise or the settle poll was what failed.
        const everyName = [...SHARED_FILES.map((f) => f.fileName), SPAN_A_ONLY_FILE.fileName];
        for (const observation of planned) {
          try {
            await backendClient.deleteAttachments({
              projectId: project.id,
              entityType: observation.entityType,
              entityId: observation.entityId,
              fileNames: everyName,
            });
          } catch (err) {
            console.warn(
              `[reusedAttachmentList fixture] attachment delete warning for ` +
                `${observation.entityType} ${observation.entityId}:`,
              err,
            );
          }
        }
        try {
          await backendClient.deleteTraces([driven.trace_id]);
        } catch (err) {
          console.warn(
            `[reusedAttachmentList fixture] trace delete warning for ${driven.trace_id}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './auto-created-environments.fixture';
