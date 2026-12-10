import { test as baseTest } from './pinned-project-overview.fixture';
import { CACHED_TOKENS_KEY } from './cached-token-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';

/**
 * The model every vector here is logged against, and the three rates its
 * built-in price row publishes.
 *
 * `gpt-4o` is not an interchangeable pick: it is a built-in-priced model that
 * publishes a cache-read rate strictly below its input rate, which is the only
 * shape that lets a cached span and its uncached twin come out at different
 * amounts — and both of those amounts clear `formatCost`'s $0.01 floor, so the
 * Logs column renders them as exact figures a UI assertion can read rather than
 * as "<$0.01".
 */
const MODEL = 'gpt-4o';
/** The vendor-prefixed spelling of the same model, as a gateway files it. */
const PREFIXED_MODEL = 'openai/gpt-4o';
const PROVIDER = 'openai';

const INPUT_RATE_PER_M = 2.5;
const CACHE_READ_RATE_PER_M = 1.25;
const OUTPUT_RATE_PER_M = 10;

const PROMPT_TOKENS = 200_000;
const COMPLETION_TOKENS = 10_000;
const CACHED_TOKENS = 50_000;

/** 150k x $2.50/M + 50k x $1.25/M + 10k x $10/M. */
const CACHED_COST =
  ((PROMPT_TOKENS - CACHED_TOKENS) * INPUT_RATE_PER_M) / 1e6 +
  (CACHED_TOKENS * CACHE_READ_RATE_PER_M) / 1e6 +
  (COMPLETION_TOKENS * OUTPUT_RATE_PER_M) / 1e6;

/** 200k x $2.50/M + 10k x $10/M — the same usage with no cached count. */
const PLAIN_COST =
  (PROMPT_TOKENS * INPUT_RATE_PER_M) / 1e6 +
  (COMPLETION_TOKENS * OUTPUT_RATE_PER_M) / 1e6;

export interface BlankProviderCostSpanSeed {
  /** Stable, namespace-free handle a spec looks a vector up by. */
  key: string;
  name: string;
  /** The `model` field as logged. */
  model: string;
  /**
   * The `provider` field as logged, or `undefined` for the vectors whose whole
   * subject is that the field is **absent**.
   *
   * `undefined` rather than `''` or `null`: the fixture omits the key from the
   * request body entirely, which is what a producer that never knew the
   * provider actually sends. A blank string is a different wire shape and the
   * resolver may well treat it differently.
   */
  provider?: string;
  /** Cached prompt tokens this vector reports, or 0 for the uncached half of a pair. */
  cachedTokens: number;
  /**
   * The cost the server must resolve from its own price table, or `null` for a
   * vector that must come back with **no price at all**.
   *
   * Never sent: every vector is logged with `usage` and no `total_cost`, so the
   * number under test is the backend's own arithmetic.
   *
   * `null` is an expectation in its own right, not a missing value — see the
   * doc comment on the fixture for why an unpriced span is the correct answer
   * here rather than a defect.
   */
  expectedCost: number | null;
  /** The arithmetic behind `expectedCost`, for the assertion message. */
  workings: string;
}

export interface BlankProviderCostSpansRef {
  traceId: string;
  spans: BlankProviderCostSpanSeed[];
  promptTokens: number;
  completionTokens: number;
  cachedTokens: number;
  inputRatePerMillion: number;
  cacheReadRatePerMillion: number;
  outputRatePerMillion: number;
  /** Sum of every vector that resolved a price — the trace's rolled-up total. */
  expectedTraceCost: number;
}

export interface BlankProviderCostSpansFixtures {
  blankProviderCostSpans: BlankProviderCostSpansRef;
}

/**
 * Four LLM spans reporting the IDENTICAL usage map, differing only in how the
 * provider reaches the price resolver.
 *
 * Every existing spec on `traces.span-model-cost-tokens` names a provider in
 * its fixture, so none of them reaches the resolver's no-provider branch at
 * all. These vectors form three pairs, each isolating one variable:
 *
 *   provider-cached  vs provider-plain    the cached count          (the 10250 discount)
 *   provider-cached  vs no-provider       the `provider` field       (priced vs unpriced)
 *   no-provider      vs prefixed-model    the vendor prefix          (provider from the model id)
 *
 * WHAT THE UNPRICED VECTOR CLAIMS. `no-provider` asserting `null` is the
 * deliberate shipped behaviour, not a reproduced defect: built-in prices are
 * keyed by *(model, provider)* and `ModelPriceResolver.findBuiltIn` returns
 * empty when the provider is absent, which the backend's own
 * `ModelPriceResolverTest` states outright. The 2.4.14 release coverage report
 * flagged "a blank-provider span priced from a built-in row" as the release's
 * top untested risk; exploration on staging established that the path does not
 * exist — `POST /model-prices/resolve` answers
 * `{"cost": "0", "cost_source": "none", "lines": []}` for a provider-less
 * `gpt-4o`. So this vector pins the ABSENCE of a price, which is what would
 * break if a future change started quietly pricing provider-less spans from a
 * built-in row. 10250's blank-provider cache behaviour remains reachable only
 * through an organization any-provider row, which no spec in this estate
 * creates.
 *
 * `prefixed-model` is what stops that absence from reading as "a provider-less
 * span can never be priced": the identical span, with the identical missing
 * `provider` field, prices at the full cached amount as soon as the vendor is
 * spelled into the model id.
 *
 * Written straight to `POST /v1/private/spans` rather than through the bridge,
 * for the reason `cached-token-spans` gives: the Python SDK normalises usage
 * keys as it re-emits them, and a dropped cached-token key would price exactly
 * like the uncached half of its own pair — the fixture would manufacture the
 * very equality the spec is looking for. The spec reads the stored `usage` and
 * the stored `provider` back and asserts both survived before it compares a
 * single cost.
 *
 * The trace is a REST write too: the bridge's `/traces` route emits through
 * `@opik.track`, which adds a root span carrying no model and no usage. That
 * span prices at nothing and would change no cost, but it would break the
 * "the trace carries exactly the seeded spans" read the spec opens with.
 */
const SPAN_SEEDS: Array<Omit<BlankProviderCostSpanSeed, 'name'>> = [
  {
    key: 'provider-cached',
    model: MODEL,
    provider: PROVIDER,
    cachedTokens: CACHED_TOKENS,
    expectedCost: CACHED_COST,
    workings: '150k x $2.50/M in + 50k x $1.25/M cache read + 10k x $10/M out',
  },
  {
    key: 'provider-plain',
    model: MODEL,
    provider: PROVIDER,
    cachedTokens: 0,
    expectedCost: PLAIN_COST,
    workings: '200k x $2.50/M in + 10k x $10/M out',
  },
  {
    key: 'no-provider',
    model: MODEL,
    // No `provider` key at all. The subject of the vector.
    cachedTokens: CACHED_TOKENS,
    expectedCost: null,
    workings:
      'no price: built-in rows are keyed by (model, provider) and findBuiltIn returns empty without a provider',
  },
  {
    key: 'prefixed-model',
    model: PREFIXED_MODEL,
    // No `provider` key either — the vendor is spelled into the model id.
    cachedTokens: CACHED_TOKENS,
    expectedCost: CACHED_COST,
    workings:
      'the openai/ prefix resolves the provider, then 150k x $2.50/M in + 50k x $1.25/M cache read + 10k x $10/M out',
  },
];

export const test = baseTest.extend<BlankProviderCostSpansFixtures>({
  blankProviderCostSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const spans: BlankProviderCostSpanSeed[] = SPAN_SEEDS.map((seed) => ({
      ...seed,
      name: `${testNamespace}-${seed.key}`,
    }));

    // Client-generated, and generated BEFORE the write, so the id teardown
    // needs exists whatever the write does and the create belongs inside the
    // `finally`'s reach. A POST that commits server-side but loses its
    // response would otherwise leave priced spans behind, which is exactly
    // what poisons the next run's cost assertions.
    const traceId = uuid7();
    const now = new Date();

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-blank-provider-cost-trace`,
        source: 'sdk',
        input: { question: 'seeded blank-provider cost resolution' },
        output: { answer: 'seeded blank-provider cost resolution' },
        startTime: now,
        endTime: now,
      });

      for (const span of spans) {
        await backendClient.createSpan({
          id: uuid7(),
          traceId,
          projectName: project.name,
          name: span.name,
          source: 'sdk',
          type: 'llm',
          model: span.model,
          // Spread, so the key is ABSENT rather than present-and-empty for the
          // two vectors whose subject is a missing provider.
          ...(span.provider ? { provider: span.provider } : {}),
          usage: {
            prompt_tokens: PROMPT_TOKENS,
            completion_tokens: COMPLETION_TOKENS,
            total_tokens: PROMPT_TOKENS + COMPLETION_TOKENS,
            // Only on the cached vectors. An explicit zero would still route
            // the span to the cache-aware calculator, which is a different
            // vector's worth of behaviour and not this pair's comparison.
            ...(span.cachedTokens > 0 ? { [CACHED_TOKENS_KEY]: span.cachedTokens } : {}),
            // No `total_cost` — deliberately. A caller that supplies a cost is
            // not exercising server-side pricing at all.
          },
        });
      }

      const ref: BlankProviderCostSpansRef = {
        traceId,
        spans,
        promptTokens: PROMPT_TOKENS,
        completionTokens: COMPLETION_TOKENS,
        cachedTokens: CACHED_TOKENS,
        inputRatePerMillion: INPUT_RATE_PER_M,
        cacheReadRatePerMillion: CACHE_READ_RATE_PER_M,
        outputRatePerMillion: OUTPUT_RATE_PER_M,
        expectedTraceCost: spans.reduce((acc, s) => acc + (s.expectedCost ?? 0), 0),
      };

      await testInfo.attach('opik.blankProviderCostSpans', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      // Swallow-and-warn, never rethrow: a delete that fails here would
      // replace whichever seeding or assertion error actually broke the test.
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces([traceId]);
        } catch (err) {
          console.warn(
            `[blankProviderCostSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './pinned-project-overview.fixture';
