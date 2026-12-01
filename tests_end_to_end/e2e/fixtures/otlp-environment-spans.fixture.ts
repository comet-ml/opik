import { expect } from '@playwright/test';
import { test as baseTest } from './suite-sidebar-conversation.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';

/** How long a just-exported OTLP span may take to become queryable. */
const QUERYABLE_TIMEOUT_MS = 120_000;

/**
 * How long the workspace environment registry may take to learn a name.
 *
 * The registration is a listener on the trace write rather than part of it, so
 * the export's own 200 says nothing about the dropdown yet — the same wait
 * `environmentThreads` takes, for the same reason.
 */
const ENVIRONMENT_REGISTERED_TIMEOUT_MS = 90_000;

/**
 * The longest `environment` the backend will store.
 *
 * `OpenTelemetryMapper` SKIPS a longer value rather than truncating it, which
 * is the distinction the `overLong` case below is about — so the seed sends
 * exactly one more than this.
 */
export const ENVIRONMENT_MAX_LENGTH = 150;

/**
 * The attribute each case puts the environment on, and where.
 *
 * One case per branch of `OpenTelemetryMapper`'s resolution, named for the
 * question it settles rather than for the attribute it sends:
 *
 * - `spanOnly` / `deploymentName` / `deploymentLegacy` — each of the three
 *   recognised keys on its own, so "this key resolves at all" is separable per
 *   key. A build that dropped one would otherwise hide behind the others.
 * - `precedence` — all three on ONE span with three DISTINCT values, which is
 *   the only shape that can say which one won. Three single-key cases agreeing
 *   individually says nothing about the order.
 * - `spanBeatsResource` — the same key at both levels, again with distinct
 *   values. Span and resource are different branches of the mapper and can
 *   regress apart.
 * - `resourceOnly` — the resource branch reached with no span attribute at all,
 *   which is what a Collector-configured service-wide environment looks like.
 * - `overLong` — one character past {@link ENVIRONMENT_MAX_LENGTH}. The
 *   interesting answer is the EMPTY STRING: stored-and-truncated and
 *   refused-and-left-unset are both plausible, and only one of them is what
 *   this PR says it does.
 */
export type OtlpEnvironmentCase =
  | 'spanOnly'
  | 'deploymentName'
  | 'deploymentLegacy'
  | 'precedence'
  | 'spanBeatsResource'
  | 'resourceOnly'
  | 'overLong';

export interface OtlpEnvironmentCaseRef {
  case: OtlpEnvironmentCase;
  /** The span's name, which is also how the spec addresses it. */
  name: string;
  /** The span the export created, resolved by name after ingestion. */
  spanId: string;
  /** The trace the SERVICE minted for this export — one trace per case. */
  traceId: string;
  /**
   * The span-level attributes this case put on the wire, verbatim.
   *
   * Carried so a spec can assert the STORED span input against what was
   * actually sent — `opik.environment` consumed, everything else left — instead
   * of rebuilding the expected names from the environment value, which couples
   * the assertion to how the fixture spells its suffixes rather than to the
   * mapper's behaviour.
   */
  spanAttributes: Record<string, string>;
  /** The resource-level attributes this case put on the wire, verbatim. */
  resourceAttributes: Record<string, string>;
  /**
   * The `environment` both the span and its trace must end up carrying.
   *
   * The empty string for `overLong`, which is a value and not an absence — see
   * `backendClient.readEntityEnvironment`, whose three answers this is the
   * middle one of.
   */
  expectedEnvironment: string;
  /**
   * Environment values this case put ON THE WIRE that must NOT have won, and so
   * must never reach the registry or any stored row.
   *
   * Load-bearing for `precedence` and `spanBeatsResource`: asserting only that
   * the winner is right would pass on a build that stored the winner AND
   * registered the losers, which is a filter offering names no row carries.
   */
  refusedValues: string[];
}

export interface OtlpEnvironmentSpansRef {
  projectId: string;
  projectName: string;
  cases: OtlpEnvironmentCaseRef[];
  /** Each case's resolved environment by case name. */
  environmentOf: Record<OtlpEnvironmentCase, string>;
  /** Each case's span id by case name. */
  spanIdOf: Record<OtlpEnvironmentCase, string>;
  /** Each case's trace id by case name. */
  traceIdOf: Record<OtlpEnvironmentCase, string>;
  /**
   * The environments that must reach the workspace registry and the dropdown —
   * every resolved value except `overLong`'s empty string, de-duplicated.
   */
  registeredEnvironments: string[];
  /**
   * Every value the exports sent that must NOT have resolved: the precedence
   * losers, the resource value the span beat, and the over-long string.
   */
  refusedEnvironments: string[];
  /**
   * The `time_range` preset a spec must open the Logs page with.
   *
   * Stated rather than inherited: the preset is persisted per project in
   * localStorage as well as carried in the URL, so a spec that did not state it
   * could inherit a window that excludes the seed. Every span here is minted at
   * the current instant, so a week-wide preset holds the whole seed at any hour.
   */
  timeRangePreset: string;
}

export interface OtlpEnvironmentSpansFixtures {
  otlpEnvironmentSpans: OtlpEnvironmentSpansRef;
}

export const test = baseTest.extend<OtlpEnvironmentSpansFixtures>({
  /**
   * Seven OTLP/JSON exports into one fresh project, one per branch of the
   * environment resolution opik#9905 added (OPIK-9426).
   *
   * Each export carries its OWN OTLP trace id, so the service mints a separate
   * Opik trace per case. That is deliberate and not incidental: the trace is
   * asserted to have taken its ROOT SPAN's environment rather than `default`,
   * which is only a question when one trace holds one case's span. A single
   * shared trace would also collide on the per-project trace upsert and lose
   * spans (see `OtelExportSpanSeed.otelTraceIdHex`).
   *
   * Seeded over the OTLP endpoint and nothing else — which is the whole point.
   * The estate's other environment fixtures (`environmentThreads`,
   * `environmentSplitThread`) write `environment` as a literal field through the
   * SDK, so they never run `OpenTelemetryMapper` at all: the attribute mapping,
   * the precedence and the length guard have no e2e exercise without this.
   *
   * ## What the fixture proves before the browser opens
   *
   * A UI assertion over an environment that never resolved cannot fail, so the
   * fixture asserts the whole resolution at the API first: every span's stored
   * environment, every trace's inherited one, the registry holding each winner,
   * and the registry NOT holding any loser. The spec's UI leg then only has to
   * ask whether the selector shows what the backend already agreed to.
   */
  otlpEnvironmentSpans: async (
    { backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const registeredToDelete: string[] = [];
    const tracesToDelete: string[] = [];

    try {
      const envName = (suffix: string) => `${testNamespace}-${suffix}`;

      const overLongValue = 'e'.repeat(ENVIRONMENT_MAX_LENGTH + 1);

      // The resolution the backend is expected to perform, stated as data so the
      // export, the expectation and the refused set cannot drift apart.
      const plan: Array<{
        case: OtlpEnvironmentCase;
        spanAttributes: Record<string, string>;
        resourceAttributes?: Record<string, string>;
        expectedEnvironment: string;
        refusedValues: string[];
      }> = [
        {
          case: 'spanOnly',
          spanAttributes: { 'opik.environment': envName('a') },
          expectedEnvironment: envName('a'),
          refusedValues: [],
        },
        {
          case: 'deploymentName',
          spanAttributes: { 'deployment.environment.name': envName('b') },
          expectedEnvironment: envName('b'),
          refusedValues: [],
        },
        {
          case: 'deploymentLegacy',
          spanAttributes: { 'deployment.environment': envName('c') },
          expectedEnvironment: envName('c'),
          refusedValues: [],
        },
        {
          case: 'precedence',
          spanAttributes: {
            'opik.environment': envName('d-opik'),
            'deployment.environment.name': envName('d-name'),
            'deployment.environment': envName('d-legacy'),
          },
          expectedEnvironment: envName('d-opik'),
          refusedValues: [envName('d-name'), envName('d-legacy')],
        },
        {
          case: 'spanBeatsResource',
          spanAttributes: { 'opik.environment': envName('e-span') },
          resourceAttributes: { 'opik.environment': envName('e-resource') },
          expectedEnvironment: envName('e-span'),
          refusedValues: [envName('e-resource')],
        },
        {
          case: 'resourceOnly',
          spanAttributes: {},
          resourceAttributes: { 'opik.environment': envName('f') },
          expectedEnvironment: envName('f'),
          refusedValues: [],
        },
        {
          case: 'overLong',
          spanAttributes: { 'opik.environment': overLongValue },
          // The empty string, not an absence: the field comes back present and
          // blank. See `readEntityEnvironment`.
          expectedEnvironment: '',
          refusedValues: [overLongValue],
        },
      ];

      const nameOf = Object.fromEntries(
        plan.map((entry) => [entry.case, `${testNamespace}-${entry.case}`]),
      ) as Record<OtlpEnvironmentCase, string>;

      // Every export is accepted, asserted per export rather than in aggregate:
      // the endpoint answers 200 with an empty body, and a refusal here stores
      // nothing at all, which would otherwise surface far below as an empty read.
      for (const entry of plan) {
        const answer = await backendClient.postOtelExport({
          projectNameHeader: project.name,
          ...(entry.resourceAttributes === undefined
            ? {}
            : { resourceAttributes: entry.resourceAttributes }),
          spans: [{ name: nameOf[entry.case], attributes: entry.spanAttributes }],
        });
        expect(
          answer.status,
          `the OTLP export for '${entry.case}' is accepted (${answer.message})`,
        ).toBe(200);
      }

      // ---- resolve what the service created ----

      await expect
        .poll(
          async () => (await backendClient.listProjectSpans({ projectId: project.id })).total,
          {
            message: 'every exported span must be queryable before anything reads them',
            timeout: QUERYABLE_TIMEOUT_MS,
            intervals: [1_000, 2_000, 5_000],
          },
        )
        .toBe(plan.length);

      const landed = await backendClient.listProjectSpans({ projectId: project.id });
      expect(
        landed.spans.length,
        'the project spans read returns as many rows as it counted',
      ).toBe(landed.total);

      const byName = new Map(landed.spans.map((span) => [span.name, span]));
      const cases: OtlpEnvironmentCaseRef[] = plan.map((entry) => {
        const span = byName.get(nameOf[entry.case]);
        // Asserted rather than optional-chained: a missing span is a seeding
        // failure, and a `?? ''` here would hand the spec an empty id to assert
        // an environment on.
        expect(span, `the export for '${entry.case}' landed exactly one named span`).toBeDefined();
        return {
          case: entry.case,
          name: nameOf[entry.case],
          spanId: span!.id,
          traceId: span!.traceId,
          spanAttributes: entry.spanAttributes,
          resourceAttributes: entry.resourceAttributes ?? {},
          expectedEnvironment: entry.expectedEnvironment,
          refusedValues: entry.refusedValues,
        };
      });

      // One trace per case, which is what makes "the trace took its root span's
      // value" a question at all.
      const traceIds = cases.map((entry) => entry.traceId);
      expect(new Set(traceIds).size, 'the service minted one trace per export').toBe(
        traceIds.length,
      );
      tracesToDelete.push(...traceIds);

      // ---- the fixture proves it can discriminate ----

      // Every span's stored environment, polled as a whole map: the export's 200
      // precedes the write becoming readable, and comparing the map rather than
      // field by field means a single wrong case does not hide the others.
      const expectedSpanEnvironments = Object.fromEntries(
        cases.map((entry) => [entry.case, entry.expectedEnvironment]),
      );
      await expect
        .poll(
          async () => {
            const read = await Promise.all(
              cases.map(async (entry) => [
                entry.case,
                await backendClient.readEntityEnvironment({ kind: 'span', id: entry.spanId }),
              ]),
            );
            return Object.fromEntries(read);
          },
          {
            message:
              'each exported span carries the environment the resolution order says it should',
            timeout: QUERYABLE_TIMEOUT_MS,
            intervals: [1_000, 2_000, 5_000],
          },
        )
        .toEqual(expectedSpanEnvironments);

      // And each trace inherited its root span's value rather than 'default'.
      await expect
        .poll(
          async () => {
            const read = await Promise.all(
              cases.map(async (entry) => [
                entry.case,
                await backendClient.readEntityEnvironment({ kind: 'trace', id: entry.traceId }),
              ]),
            );
            return Object.fromEntries(read);
          },
          {
            message: "each minted trace took its root span's environment",
            timeout: QUERYABLE_TIMEOUT_MS,
            intervals: [1_000, 2_000, 5_000],
          },
        )
        .toEqual(expectedSpanEnvironments);

      const registeredEnvironments = [
        ...new Set(
          cases.map((entry) => entry.expectedEnvironment).filter((value) => value !== ''),
        ),
      ];
      const refusedEnvironments = [...new Set(cases.flatMap((entry) => entry.refusedValues))];
      expect(
        registeredEnvironments.filter((value) => refusedEnvironments.includes(value)),
        'no value is expected both to win and to be refused',
      ).toEqual([]);

      // The registry is what the dropdown is built from, so a resolved value
      // that never reaches it is a filter nobody can select. Polled: the
      // registration is a listener on the trace write.
      await expect
        .poll(
          async () => {
            const known = new Set((await backendClient.listEnvironments()).map((e) => e.name));
            return registeredEnvironments.every((value) => known.has(value));
          },
          {
            message:
              'every resolved environment must reach the workspace registry — the Logs ' +
              'dropdown is built from it',
            timeout: ENVIRONMENT_REGISTERED_TIMEOUT_MS,
            intervals: [2_000, 2_000, 5_000],
          },
        )
        .toBe(true);
      registeredToDelete.push(...registeredEnvironments);

      // The other half of the same claim, and the one a "winner is correct"
      // assertion misses: a precedence loser that was ALSO registered leaves the
      // dropdown offering a name no row carries. Asserted after the winners have
      // settled, so an empty registry cannot pass it.
      const knownNames = (await backendClient.listEnvironments()).map((e) => e.name);
      for (const refused of refusedEnvironments) {
        expect(
          knownNames,
          `'${refused.slice(0, 40)}' lost the resolution, so it must not be in the registry`,
        ).not.toContain(refused);
      }

      const ref: OtlpEnvironmentSpansRef = {
        projectId: project.id,
        projectName: project.name,
        cases,
        environmentOf: Object.fromEntries(
          cases.map((entry) => [entry.case, entry.expectedEnvironment]),
        ) as Record<OtlpEnvironmentCase, string>,
        spanIdOf: Object.fromEntries(cases.map((entry) => [entry.case, entry.spanId])) as Record<
          OtlpEnvironmentCase,
          string
        >,
        traceIdOf: Object.fromEntries(cases.map((entry) => [entry.case, entry.traceId])) as Record<
          OtlpEnvironmentCase,
          string
        >,
        registeredEnvironments,
        refusedEnvironments,
        timeRangePreset: 'past7days',
      };

      await testInfo.attach('opik.otlpEnvironmentSpans', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          if (tracesToDelete.length > 0) await backendClient.deleteTraces(tracesToDelete);
        } catch (err) {
          // Never rethrow from teardown: a cleanup failure must not replace the
          // test's own error.
          console.warn('[otlpEnvironmentSpans fixture] trace delete warning:', err);
        }
        try {
          // Environments cascade with neither the project nor the run-prefix
          // sweep in global-teardown, so the names this seed caused to exist are
          // deleted by id here or they stay in the workspace for good. Resolved
          // by exact name, never by prefix: the workspace is shared.
          const mine = (await backendClient.listEnvironments()).filter((e) =>
            registeredToDelete.includes(e.name),
          );
          await backendClient.deleteEnvironments(mine.map((e) => e.id));
        } catch (err) {
          console.warn('[otlpEnvironmentSpans fixture] environment delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './suite-sidebar-conversation.fixture';
