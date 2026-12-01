import { test as baseTest } from './automation-tag-routed-traces.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type BackendClient } from '../core/backend';
import type { SdkClient } from '../core/sdk';

/**
 * The task input each item's run carries, inside the SDK wrapper's `input`.
 *
 * Written as `{ messages: [...] }` rather than a bare string because that is
 * the shape the OpenAI mapper recognises for an input, and the User bubble is
 * half of what the suite sidebar now has to render: a wrapper whose input stayed
 * unmapped would render the Assistant bubble alone and look entirely healthy.
 */
export const SUITE_TASK_INPUT = 'Which city is the capital of France?';

/** The task's result, as the playground-shaped `{ output: ... }` carries it. */
export const SUITE_TASK_RESULT = 'Paris is the capital of France.';

/**
 * The result's sibling keys — everything the messages view does NOT render.
 *
 * Three different JSON types (number, list, string), for the reason
 * `experimentMessagePanel` gives: a hint built from only the scalar keys would
 * otherwise pass. All three are top-level siblings of `output`, which is what
 * `getHiddenOutputKeys` lists for a `playground`-format payload
 * (`omit(output, 'output')`).
 */
export const SUITE_OUTPUT_SIBLINGS = {
  retrieval_score: 0.42,
  sources: ['wiki', 'atlas'],
  trace_note: 'grounded',
} as const;

/**
 * The key names the hint must list, in the order it must list them.
 *
 * Alphabetical, and not by accident: the backend stores a JSON object with its
 * keys sorted, so `Object.keys` in the frontend sees them this way whatever
 * order the seed was written in. Declared here so a spec asserts the hint's
 * WHOLE sentence — a key dropped and a key leaked in both have to fail, and a
 * containment check per key could catch neither.
 */
export const SUITE_HIDDEN_OUTPUT_KEYS = ['retrieval_score', 'sources', 'trace_note'] as const;

/** The hidden-keys hint, verbatim as `ExperimentMessagesViewer` renders it. */
export const SUITE_HIDDEN_KEYS_HINT =
  `Also in the output, not shown here: ${SUITE_HIDDEN_OUTPUT_KEYS.join(', ')}. ` +
  'Use the raw view to see them.';

/** The neighbouring row's own result, so "a different row" is a claim by text. */
export const NEIGHBOUR_TASK_INPUT = 'And which river runs through it?';
export const NEIGHBOUR_TASK_RESULT = 'The Seine runs through Paris.';

/** The bare-message-array item's result — the shape the 35fdb8d push fixed. */
export const BARE_ARRAY_TASK_INPUT = 'Name one bridge over it.';
export const BARE_ARRAY_TASK_RESULT = 'Pont Neuf crosses the Seine.';

/** The two-run item's per-run results, in seed order. */
export const TWO_RUN_TASK_INPUT = 'How many arrondissements are there?';
export const TWO_RUN_TASK_RESULTS = [
  'There are twenty arrondissements.',
  'Paris has twenty arrondissements.',
] as const;

/** One run of one item: the payload written, and what the panel owes for it. */
export interface SuiteSidebarRunSeed {
  traceId: string;
  /** The task input the User bubble must carry. */
  taskInput: string;
  /** The task result the Assistant bubble must carry. */
  taskResult: string;
  /**
   * The `output` half of the wrapper, verbatim as written.
   *
   * What the messages view's Copy control must yield — the task result alone,
   * without the `input` the SDK wraps around it.
   */
  taskOutput: unknown;
  /** The whole `{ input, output }` wrapper, which the RAW view must show. */
  wrapper: Record<string, unknown>;
}

/** One dataset item of a suite experiment, with every run linked to it. */
export interface SuiteSidebarItemSeed {
  /** A name for failure messages — not read by the product. */
  label: string;
  /**
   * The dataset item id, which is also the compare grid's row id and the value
   * the sidebar carries in the `row` search param.
   */
  datasetItemId: string;
  /** The runs linked to this item, in seed order. */
  runs: SuiteSidebarRunSeed[];
}

/** One `evaluation_suite` experiment over its own dataset. */
export interface SuiteSidebarSuiteSeed {
  datasetId: string;
  datasetName: string;
  experimentId: string;
  experimentName: string;
  /** Every item of this suite, which is also every ROW of its compare grid. */
  items: SuiteSidebarItemSeed[];
}

export interface SuiteSidebarConversationRef {
  projectId: string;
  /**
   * The suite whose every row is run exactly ONCE.
   *
   * Uniform on purpose — see the fixture's note on why the two-run item is not
   * in here.
   */
  singleRun: SuiteSidebarSuiteSeed;
  /** A wrapper whose result renders as a conversation, with three hidden keys. */
  conversation: SuiteSidebarItemSeed;
  /** A second single-run row, so the open row always has a neighbour. */
  neighbour: SuiteSidebarItemSeed;
  /** A row whose result is a BARE message array, which must raise no hint. */
  bareArray: SuiteSidebarItemSeed;
  /** The suite holding the one item run twice, on its own. */
  multiRun: SuiteSidebarSuiteSeed;
  /** That item: one dataset item, two runs, each carrying its own result. */
  twoRuns: SuiteSidebarItemSeed;
}

export interface SuiteSidebarConversationFixtures {
  suiteSidebarConversation: SuiteSidebarConversationRef;
}

/** How long a seeded experiment may take to become readable on the compare API. */
const QUERYABLE_TIMEOUT_MS = 120_000;
const POLL_MS = 2_000;
/** How long a REST-written trace may take to read back by id. */
const READABLE_TIMEOUT_MS = 30_000;

/**
 * Two `evaluation_suite` experiments whose runs are stored the way the SDK
 * stores a test-suite run — the `{ input, output }` wrapper — so the sidebar's
 * conversation branch is entered at all (opik#9888, OPIK-9447).
 *
 * The shape is the whole point, and it is NOT the shape
 * `suiteExperimentRunMedia` seeds. That fixture writes the unwrapped
 * `{ output: '<string>' }`, on which `outputRendersAsMessages(wrapper.output)`
 * is false for a string — so it renders in the raw highlighter and never reaches
 * the branch this one exists for. Reusing it here would have left the new code
 * untested while looking like coverage of it.
 *
 * **Why TWO suites rather than one dataset holding everything.** The raw/messages
 * mode lives in `ExperimentRunOutput`'s own state, which survives only as long as
 * React keeps that component mounted; the sidebar swaps the item underneath it
 * rather than remounting, which is what makes the mode per-item at all. But
 * `MultiRunTabs` renders a DIFFERENT tree for an item with several runs
 * (`experimentItems.length <= 1` short-circuits to a bare body), so stepping
 * between a single-run row and a multi-run one remounts the subtree and the mode
 * is genuinely lost. Row order in the compare grid is the backend's to choose, so
 * a grid mixing the two shapes makes "the mode is remembered per row" pass or
 * fail on which row happened to be adjacent — this cost one flaky run to find.
 * `singleRun` therefore holds only single-run rows, and the multi-run axis gets a
 * suite of its own where the shape never changes either.
 *
 * Each item within `singleRun` is a case the others cannot stand in for:
 *
 *   `conversation` carries three sibling keys, so the hidden-keys hint has
 *   something to name and a dropped key is a failure a spec can see.
 *
 *   `neighbour` carries NO sibling keys, so it must raise no hint — which is
 *   what makes the hint a property of the payload rather than of the panel
 *   always rendering one. It is also the row to step to and back from.
 *
 *   `bareArray` stores its result as `[{ role, content }]`. `omit` over an array
 *   returns an object keyed "0", "1", … , which is exactly the hint `35fdb8d`
 *   fixed; an object-shaped result cannot reach that path.
 *
 * Seeded over REST rather than through a real suite run for the reason
 * `suiteExperimentRunMedia` gives: `evaluation_method` is the only thing that
 * decides which sidebar the Items tab mounts, and reaching the suite panel
 * through an actual run means an LLM judging assertions — neither deterministic
 * nor free. Every payload here is a fixed string: no model, no wall clock.
 *
 * Teardown deletes each experiment, then each dataset, then every trace — none
 * of the three cascades with the project, and `global-teardown`'s run-prefix
 * sweep reaches the first two only.
 */
export const test = baseTest.extend<SuiteSidebarConversationFixtures>({
  suiteSidebarConversation: async (
    { sdkClient, backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const conversation = buildItem('conversation', [
      {
        taskInput: SUITE_TASK_INPUT,
        taskResult: SUITE_TASK_RESULT,
        taskOutput: { output: SUITE_TASK_RESULT, ...SUITE_OUTPUT_SIBLINGS },
      },
    ]);
    const neighbour = buildItem('neighbour', [
      {
        taskInput: NEIGHBOUR_TASK_INPUT,
        taskResult: NEIGHBOUR_TASK_RESULT,
        taskOutput: { output: NEIGHBOUR_TASK_RESULT },
      },
    ]);
    const bareArray = buildItem('bareArray', [
      {
        taskInput: BARE_ARRAY_TASK_INPUT,
        taskResult: BARE_ARRAY_TASK_RESULT,
        taskOutput: [{ role: 'assistant', content: BARE_ARRAY_TASK_RESULT }],
      },
    ]);
    const twoRuns = buildItem(
      'twoRuns',
      TWO_RUN_TASK_RESULTS.map((taskResult) => ({
        taskInput: TWO_RUN_TASK_INPUT,
        taskResult,
        taskOutput: { output: taskResult },
      })),
    );

    const singleRunItems = [conversation, neighbour, bareArray];
    const multiRunItems = [twoRuns];
    const allRuns = [...singleRunItems, ...multiRunItems].flatMap((item) => item.runs);

    const created: Array<{ experimentId: string; datasetId: string; label: string }> = [];
    let seededTraces = false;
    try {
      const singleRun = await seedSuite({
        sdkClient,
        backendClient,
        project,
        testNamespace,
        slug: 'rows',
        description: 'wrapper-shaped single-run suite rows for the sidebar conversation view',
        items: singleRunItems,
        onCreated: (entry) => created.push(entry),
        markTracesSeeded: () => {
          seededTraces = true;
        },
      });
      const multiRun = await seedSuite({
        sdkClient,
        backendClient,
        project,
        testNamespace,
        slug: 'runs',
        description: 'one wrapper-shaped suite item run twice, for the per-run raw mode',
        items: multiRunItems,
        onCreated: (entry) => created.push(entry),
        markTracesSeeded: () => {
          seededTraces = true;
        },
      });

      const ref: SuiteSidebarConversationRef = {
        projectId: project.id,
        singleRun,
        conversation,
        neighbour,
        bareArray,
        multiRun,
        twoRuns,
      };

      await testInfo.attach('opik.suiteSidebarConversation', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        const safe = async (what: string, fn: () => Promise<unknown>): Promise<void> => {
          try {
            await fn();
          } catch (err) {
            console.warn(`[suiteSidebarConversation fixture] delete warning for ${what}:`, err);
          }
        };
        for (const entry of created) {
          await safe(`experiment ${entry.label}`, () =>
            backendClient.deleteExperiment(entry.experimentId),
          );
          await safe(`dataset ${entry.label}`, () => backendClient.deleteDataset(entry.datasetId));
        }
        if (seededTraces) {
          await safe(`${allRuns.length} traces`, () =>
            backendClient.deleteTraces(allRuns.map((run) => run.traceId)),
          );
        }
      }
    }
  },
});

/**
 * Seed one `evaluation_suite` experiment over its own dataset, and prove it
 * landed before handing it back.
 *
 * Shared between the two suites rather than written twice so that neither can
 * drift from the other on the one field that decides which sidebar mounts.
 */
async function seedSuite(args: {
  sdkClient: SdkClient;
  backendClient: BackendClient;
  project: { id: string; name: string };
  testNamespace: string;
  /** A short suffix distinguishing the two datasets inside the run prefix. */
  slug: string;
  description: string;
  items: SuiteSidebarItemSeed[];
  onCreated: (entry: { experimentId: string; datasetId: string; label: string }) => void;
  markTracesSeeded: () => void;
}): Promise<SuiteSidebarSuiteSeed> {
  const { backendClient, project, testNamespace, slug, items } = args;
  const datasetName = `${testNamespace}-${slug}-ds`;
  const experimentName = `${testNamespace}-${slug}-exp`;
  const experimentId = uuid7();
  const runs = items.flatMap((item) => item.runs);

  const dataset = await args.sdkClient.python.createDataset({
    project_name: project.name,
    name: datasetName,
    description: args.description,
  });
  args.onCreated({ experimentId, datasetId: dataset.id, label: experimentName });

  await backendClient.writeDatasetItemsBatch({
    datasetId: dataset.id,
    items: items.map((item) => ({
      id: item.datasetItemId,
      data: { input: item.runs[0].taskInput },
    })),
  });

  await backendClient.createTracesBatch({
    projectName: project.name,
    traces: runs.map((run, index) => ({
      id: run.traceId,
      name: `${testNamespace}-${slug}-trace-${index}`,
      input: { input: run.taskInput },
      output: run.wrapper,
    })),
  });
  args.markTracesSeeded();

  await backendClient.createExperiment({
    id: experimentId,
    name: experimentName,
    datasetName,
    projectName: project.name,
    evaluationMethod: 'evaluation_suite',
  });

  await backendClient.createExperimentItems(
    items.flatMap((item) =>
      item.runs.map((run) => ({
        experimentId,
        datasetItemId: item.datasetItemId,
        traceId: run.traceId,
      })),
    ),
  );

  // Prove the seed can discriminate, server-side, before any browser opens.
  //
  // Every assertion these specs make is about how a payload is SPLIT, so an
  // ingest that reshaped one — a wrapper flattened, a sibling key dropped, an
  // array stored as an object — would leave the split looking wrong and read as
  // the rendering defect the specs hunt rather than as the setup fault it is.
  for (const run of runs) {
    await waitForStoredWrapper(backendClient, run);
  }

  // `evaluation_method` decides which of the two sidebars mounts. Without it
  // the Items tab renders `CompareExperimentsPanel` and every assertion below
  // would be against the wrong component.
  const rendered = await backendClient.getExperimentRenderFields(experimentId);
  if (rendered.evaluationMethod !== 'evaluation_suite') {
    throw new Error(
      `[suiteSidebarConversation fixture] experiment ${experimentId} stored ` +
        `evaluation_method=${rendered.evaluationMethod}, not 'evaluation_suite' — the Items tab ` +
        'would mount CompareExperimentsPanel instead of the suite sidebar',
    );
  }
  if (rendered.projectId !== project.id) {
    throw new Error(
      `[suiteSidebarConversation fixture] experiment ${experimentId} stored ` +
        `project_id=${rendered.projectId}, expected ${project.id} — the sidebar sources the ` +
        'attachment project from here',
    );
  }

  await waitForRows(backendClient, dataset.id, experimentId, items);

  return {
    datasetId: dataset.id,
    datasetName,
    experimentId,
    experimentName,
    items,
  };
}

/**
 * Build one item's seed, wrapping each run's result the way the SDK stores it.
 *
 * The wrapper is assembled here rather than at each call site so that no seed
 * can accidentally write the UNWRAPPED shape — which renders in the raw
 * highlighter and would make the conversation assertions fail for the one reason
 * that has nothing to do with the code under test.
 */
function buildItem(
  label: string,
  runs: Array<Omit<SuiteSidebarRunSeed, 'traceId' | 'wrapper'>>,
): SuiteSidebarItemSeed {
  return {
    label,
    datasetItemId: uuid7(),
    runs: runs.map((run) => ({
      ...run,
      traceId: uuid7(),
      wrapper: {
        input: { messages: [{ role: 'user', content: run.taskInput }] },
        output: run.taskOutput,
      } as Record<string, unknown>,
    })),
  };
}

/**
 * A payload as a string that does not depend on key ORDER.
 *
 * The backend stores a JSON object with its keys sorted, so a plain
 * `JSON.stringify` comparison against the seed fails on an ingest that was
 * perfectly faithful. Arrays keep their order, which matters: the bare-array
 * item's whole point is that its result is a LIST and not an object.
 */
const canonical = (value: unknown): string =>
  JSON.stringify(value, (_key, nested) =>
    nested !== null && typeof nested === 'object' && !Array.isArray(nested)
      ? Object.fromEntries(
          Object.entries(nested as Record<string, unknown>).sort(([a], [b]) => a.localeCompare(b)),
        )
      : nested,
  );

/** Block until one run's trace reads back with the whole wrapper as written. */
async function waitForStoredWrapper(
  backendClient: BackendClient,
  run: SuiteSidebarRunSeed,
): Promise<void> {
  const start = Date.now();
  let seen: unknown = 'never became readable';
  while (Date.now() - start < READABLE_TIMEOUT_MS) {
    const payload = await backendClient.getTracePayload(run.traceId);
    if (payload !== null) {
      seen = payload.output;
      if (canonical(payload.output) === canonical(run.wrapper)) return;
    }
    await new Promise((r) => setTimeout(r, POLL_MS));
  }
  throw new Error(
    `[suiteSidebarConversation fixture] trace ${run.traceId} did not store its wrapper as ` +
      `written after ${Date.now() - start}ms: ${JSON.stringify(seen)}`,
  );
}

/**
 * Block until the compare read reports every seeded row with all of its runs.
 *
 * Per row and not just the total: the panel renders its run tabs off
 * `experiment_items`, so a row that landed with one of its two runs would show a
 * single body and the per-run assertions would fail looking for a tab list.
 */
async function waitForRows(
  backendClient: BackendClient,
  datasetId: string,
  experimentId: string,
  items: SuiteSidebarItemSeed[],
): Promise<void> {
  const start = Date.now();
  let seen = 'no answer yet';
  while (Date.now() - start < QUERYABLE_TIMEOUT_MS) {
    const answer = await backendClient.compareItemsPairedPage({
      datasetId,
      experimentIds: [experimentId],
      page: 1,
      size: 50,
    });
    const counts = items.map((item) => {
      const row = answer.rows.find((candidate) => candidate.id === item.datasetItemId);
      return { label: item.label, want: item.runs.length, got: row?.experimentItems.length ?? 0 };
    });
    if (counts.every((count) => count.got === count.want)) return;
    seen = counts.map((count) => `${count.label}: ${count.got}/${count.want}`).join(', ');
    await new Promise((r) => setTimeout(r, POLL_MS));
  }
  throw new Error(
    `[suiteSidebarConversation fixture] experiment ${experimentId} did not report every row ` +
      `with all of its runs after ${Date.now() - start}ms — ${seen}`,
  );
}

export { expect } from './automation-tag-routed-traces.fixture';
