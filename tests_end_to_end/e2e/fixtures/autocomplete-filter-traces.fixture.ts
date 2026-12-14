import { test as baseTest } from './blank-provider-cost-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';

/**
 * The three metadata keys, two error types and two tags the population carries.
 *
 * Every value is spelled so that the fragment a spec types is a PREFIX shared
 * by at least two of them, and so that the fragment is itself a valid
 * `contains` filter matching a DIFFERENT number of rows than the value picked
 * from it. That is what makes a type-then-pick spec able to fail:
 *
 *   metadata  "cujze"     matches no key at all   -> 0 rows, vs cujzenith's 3
 *   tags      "cujtagze"  is contained by both    -> 5 rows, vs cujtagzenith's 3
 *   error     "Cuj"       is contained by both    -> 3 rows, vs CujAlphaError's 2
 *
 * So a build that filed the typed fragment instead of the picked suggestion is
 * caught twice over: by the value in the URL, and by the row count. A set of
 * values where the fragment and the pick happened to select the same rows would
 * give a spec that passed either way.
 */
export const META_ZENITH = 'cujzenith';
export const META_ZEBRA = 'cujzebra';
export const META_ZONE = 'cujzone';
/** The value every seeded trace stores under its own metadata key. */
export const META_VALUE = 'yes';

export const TAG_ZENITH = 'cujtagzenith';
export const TAG_ZEBRA = 'cujtagzebra';

export const ERROR_ALPHA = 'CujAlphaError';
export const ERROR_BETA = 'CujBetaError';

export interface AutocompleteFilterTraceSeed {
  /** Stable, namespace-free handle a spec looks a trace up by. */
  key: string;
  name: string;
  metadataKey: string;
  tag: string | null;
  errorType: string | null;
}

export interface AutocompleteFilterTracesRef {
  traceIds: string[];
  traces: AutocompleteFilterTraceSeed[];
  /** How many traces each pickable value selects, as the spec asserts them. */
  expected: {
    metadataZenith: number;
    tagZenith: number;
    errorAlpha: number;
    /** What the typed FRAGMENT would select instead, if it were filed. */
    tagFragment: number;
    errorFragment: number;
  };
}

export interface AutocompleteFilterTracesFixtures {
  autocompleteFilterTraces: AutocompleteFilterTracesRef;
}

const TRACE_SEEDS: Array<Omit<AutocompleteFilterTraceSeed, 'name'>> = [
  { key: 'zenith-1', metadataKey: META_ZENITH, tag: TAG_ZENITH, errorType: ERROR_ALPHA },
  { key: 'zenith-2', metadataKey: META_ZENITH, tag: TAG_ZENITH, errorType: ERROR_ALPHA },
  { key: 'zenith-3', metadataKey: META_ZENITH, tag: TAG_ZENITH, errorType: null },
  { key: 'zebra-1', metadataKey: META_ZEBRA, tag: TAG_ZEBRA, errorType: ERROR_BETA },
  { key: 'zebra-2', metadataKey: META_ZEBRA, tag: TAG_ZEBRA, errorType: null },
  { key: 'zone-1', metadataKey: META_ZONE, tag: null, errorType: null },
];

/**
 * Six traces in one project whose metadata keys, tags and error types are what
 * the Logs filter chips' autocompletes offer as suggestions.
 *
 * Seeded over REST rather than through the bridge because the metadata KEY is
 * the subject: the Metadata chip's key autocomplete is populated from the
 * project's own metadata paths, so the spec needs to decide exactly which paths
 * exist, and the Python SDK re-shapes what it is handed.
 *
 * Tags go on the CREATE, not through a follow-up `updateTraceTags`. That is not
 * a style choice — see the `tags` doc comment on `createTraceWithSource`: a
 * PATCH issued before its own trace is queryable lands as a partial insert that
 * keeps only the fields it carried, losing `start_time`, and the trace then
 * falls outside the Logs table's time window while still being returned by an
 * unwindowed API read. Seeding this fixture that way against staging produced
 * exactly that: six traces at the API, four rows in the table.
 *
 * Teardown deletes the traces rather than relying on the project delete:
 * deleting a project does NOT delete its traces, and `global-teardown`'s
 * prefix sweep knows nothing about them.
 */
export const test = baseTest.extend<AutocompleteFilterTracesFixtures>({
  autocompleteFilterTraces: async (
    { backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const traces: AutocompleteFilterTraceSeed[] = TRACE_SEEDS.map((seed) => ({
      ...seed,
      name: `${testNamespace}-${seed.key}`,
    }));
    // Minted up front so teardown has every id whatever the writes do.
    const traceIds = traces.map(() => uuid7());
    const now = new Date();

    try {
      for (const [index, seed] of traces.entries()) {
        await backendClient.createTraceWithSource({
          id: traceIds[index],
          projectName: project.name,
          name: seed.name,
          source: 'sdk',
          input: { question: seed.key },
          output: { answer: seed.key },
          metadata: { [seed.metadataKey]: META_VALUE },
          ...(seed.tag ? { tags: [seed.tag] } : {}),
          ...(seed.errorType
            ? {
                errorInfo: {
                  exceptionType: seed.errorType,
                  message: `${seed.key} failed`,
                  traceback: `Traceback: ${seed.key}`,
                },
              }
            : {}),
          startTime: now,
          endTime: now,
        });
      }

      const ref: AutocompleteFilterTracesRef = {
        traceIds,
        traces,
        expected: {
          metadataZenith: traces.filter((t) => t.metadataKey === META_ZENITH).length,
          tagZenith: traces.filter((t) => t.tag === TAG_ZENITH).length,
          errorAlpha: traces.filter((t) => t.errorType === ERROR_ALPHA).length,
          tagFragment: traces.filter((t) => t.tag !== null).length,
          errorFragment: traces.filter((t) => t.errorType !== null).length,
        },
      };

      await testInfo.attach('opik.autocompleteFilterTraces', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      // Swallow-and-warn, never rethrow: a delete that fails here would replace
      // whichever seeding or assertion error actually broke the test.
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces(traceIds);
        } catch (err) {
          console.warn('[autocompleteFilterTraces fixture] delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './blank-provider-cost-spans.fixture';
