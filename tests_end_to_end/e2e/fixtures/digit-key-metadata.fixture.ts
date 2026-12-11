import { test as baseTest, expect } from './project-leaderboard-experiments.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type SpanBatchSeed } from '../core/backend';

/**
 * The metadata keys every seeded entity carries, and the one control beside
 * them.
 *
 * The first four are the shapes `JsonPathUtils` could not render as an unquoted
 * JSONPath segment before opik#10264 (OPIK-9682): a key that reads as a number
 * in scientific notation, one that starts with a digit and continues with
 * letters, one with an underscore separator, and one that is all digits.
 * ClickHouse refused each of them, which made a metadata filter on such a key
 * return an empty trace/span list and made project metrics answer HTTP 500.
 *
 * `model_name` is the CONTROL and is not decoration. It starts with a letter,
 * so it takes the dot-notation branch the fix left alone. Without it, a build
 * that had broken metadata filtering *altogether* would satisfy every
 * "the digit key returns one row" assertion below by returning one row for
 * nothing at all — and a build that rejected every filter would look identical
 * to one that rejected only these four.
 */
export const DIGIT_METADATA_KEYS = ['1e5', '0EGy', '1_000', '42'] as const;
export const CONTROL_METADATA_KEY = 'model_name';

/** Every key the seed writes — the four under test plus the control. */
export const ALL_METADATA_KEYS = [
  ...DIGIT_METADATA_KEYS,
  CONTROL_METADATA_KEY,
] as const;

/**
 * The per-entity metadata VALUE, which is what makes a wrong match
 * distinguishable from no match.
 *
 * Every entity carries the same five keys, so the key alone cannot select one:
 * only the value can. A filter that resolved its JSONPath but bound the wrong
 * key would come back with three rows rather than one, and a filter that
 * matched on key presence alone would do the same — both of which a seed where
 * only one entity carried the key would have passed.
 */
export const ALPHA = 'alpha';
export const BETA = 'beta';
export const GAMMA = 'gamma';
export const SEEDED_VALUES = [ALPHA, BETA, GAMMA] as const;

/** A value no seeded entity carries, for the "matches nothing" assertion. */
export const UNMATCHED_VALUE = 'delta';

export interface DigitKeyMetadataRef {
  /** Trace ids in `SEEDED_VALUES` order, so `traceIds[0]` is the alpha trace. */
  traceIds: string[];
  /** Span ids in the same order — `spanIds[1]` is the beta span. */
  spanIds: string[];
  /** The alpha trace, the row every trace-side filter must select on its own. */
  alphaTraceId: string;
  /** The beta span, the row every span-side filter must select on its own. */
  betaSpanId: string;
  /** How many traces the project holds, as the unfiltered control reads it. */
  traceCount: number;
}

export interface DigitKeyMetadataFixtures {
  digitKeyMetadata: DigitKeyMetadataRef;
}

/**
 * Three traces and three spans in one project, each carrying the SAME five
 * metadata keys under a value of its own.
 *
 * Seeded over REST rather than through the Python SDK because the metadata KEY
 * is the subject: the SDK re-shapes what it is handed, and a key like `1_000`
 * surviving verbatim to ClickHouse is the whole precondition.
 *
 * One span per trace rather than three under one, so the span listing's own
 * answer is three rows and a span-side filter has the same discriminating work
 * to do as the trace-side one.
 *
 * The seed is asserted to be QUERYABLE before `use()` hands it over. Ingestion
 * is eventually consistent, and every assertion downstream is of the form
 * "exactly these rows come back" — which a seed that had not landed yet would
 * satisfy by returning nothing at all, for all four keys, looking exactly like
 * the regression this spec exists to catch.
 *
 * Teardown deletes the traces explicitly: deleting a project does not delete
 * its traces (nor the spans under them), and `global-teardown`'s run-prefix
 * sweep knows about neither.
 */
export const test = baseTest.extend<DigitKeyMetadataFixtures>({
  digitKeyMetadata: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    // Minted up front so teardown holds every id whatever the writes do.
    const traceIds = SEEDED_VALUES.map(() => uuid7());
    const spanIds = SEEDED_VALUES.map(() => uuid7());
    const metadataFor = (value: string): Record<string, unknown> =>
      Object.fromEntries(ALL_METADATA_KEYS.map((key) => [key, value]));

    try {
      const now = new Date();
      const spans: SpanBatchSeed[] = [];
      for (const [index, value] of SEEDED_VALUES.entries()) {
        await backendClient.createTraceWithSource({
          id: traceIds[index],
          projectName: project.name,
          name: `${testNamespace}-trace-${value}`,
          // The Logs table reads with a `source = sdk` filter, as every other
          // seed here does; a trace written under any other source is invisible
          // to it and the UI half of this spec would read an empty table.
          source: 'sdk',
          input: { question: value },
          output: { answer: value },
          metadata: metadataFor(value),
          startTime: now,
          endTime: now,
        });
        spans.push({
          id: spanIds[index],
          traceId: traceIds[index],
          name: `${testNamespace}-span-${value}`,
          type: 'llm',
          startTime: now,
          endTime: now,
          metadata: metadataFor(value),
        });
      }
      await backendClient.createSpansBatch({ projectName: project.name, spans });

      // Both collections, by id and in full: an unfiltered read that answered
      // the three traces but only two spans would leave a span-side absence
      // assertion below passing for the wrong reason.
      await expect
        .poll(
          async () => {
            const [traces, spansSeen] = await Promise.all([
              backendClient.listTraceIds({ projectId: project.id }),
              backendClient.listSpanIds({ projectId: project.id }),
            ]);
            return {
              traces: [...traces].sort(),
              spans: [...spansSeen].sort(),
            };
          },
          {
            message:
              'all three traces and all three spans must be queryable before any filter is ' +
              'applied — an unlanded seed answers every filter with nothing, which is what a ' +
              'regression here looks like',
            timeout: 60_000,
          },
        )
        .toEqual({ traces: [...traceIds].sort(), spans: [...spanIds].sort() });

      const ref: DigitKeyMetadataRef = {
        traceIds,
        spanIds,
        alphaTraceId: traceIds[SEEDED_VALUES.indexOf(ALPHA)],
        betaSpanId: spanIds[SEEDED_VALUES.indexOf(BETA)],
        traceCount: SEEDED_VALUES.length,
      };
      await testInfo.attach('opik.digitKeyMetadata', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });
      await use(ref);
    } finally {
      // Swallow-and-warn, never rethrow: a delete that failed here would
      // replace whichever seeding or assertion error actually broke the test.
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces(traceIds);
        } catch (err) {
          console.warn('[digitKeyMetadata fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './project-leaderboard-experiments.fixture';
