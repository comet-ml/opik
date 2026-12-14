import { test as baseTest } from './genai-parts-thread.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { OtelAttributeValue, OtelSpanSeed } from '../core/backend';

/**
 * The Bedrock-served model this release's new `otel_genai` variant is about, and
 * the row every amount below comes from.
 *
 * `anthropic.claude-sonnet-4-5-20250929-v1:0` under provider `bedrock`:
 *
 *   input_cost_per_token                3e-06
 *   output_cost_per_token             1.5e-05
 *   cache_read_input_token_cost         3e-07
 *   cache_creation_input_token_cost  3.75e-06
 *
 * Four distinct rates, which is what makes the vectors below distinguishable at
 * all: a cache count left in the fresh-input bucket, or a write priced as a
 * read, lands on a different number. The row also publishes an `above_200k`
 * tier — every vector here is an 18k-token span, two orders of magnitude under
 * it, so only the base rates are ever in play.
 */
export const BEDROCK_CACHE_MODEL = 'anthropic.claude-sonnet-4-5-20250929-v1:0';
export const BEDROCK_CACHE_PROVIDER = 'bedrock';

const INPUT_RATE = 3e-6;
const OUTPUT_RATE = 1.5e-5;
const CACHE_READ_RATE = 3e-7;
const CACHE_WRITE_RATE = 3.75e-6;

/**
 * ONE semantic usage, which the vectors below spell four different ways: 10,000
 * fresh input tokens, 5,000 read from the cache, 2,000 written to it, 1,000 of
 * output.
 *
 * The gross prompt — 17,000 — is what an OTel GenAI instrumentation reports as
 * `input_tokens`, because that convention counts the cache INSIDE the input.
 * Bedrock Converse reports 10,000 and the cache beside it. Recovering one from
 * the other is the mapping under test.
 */
const FRESH_INPUT = 10_000;
const CACHE_READ = 5_000;
const CACHE_WRITE = 2_000;
const OUTPUT = 1_000;
/** What an OTel GenAI producer reports as the input: the cache is inside it. */
const GROSS_INPUT = FRESH_INPUT + CACHE_READ + CACHE_WRITE;

/**
 * $0.054 — the price of that usage once each bucket bills at its own rate.
 *
 *   10,000 x $3/M in + 5,000 x $0.3/M cache read
 *   + 2,000 x $3.75/M cache write + 1,000 x $15/M out
 */
const CACHED_COST =
  FRESH_INPUT * INPUT_RATE +
  CACHE_READ * CACHE_READ_RATE +
  CACHE_WRITE * CACHE_WRITE_RATE +
  OUTPUT * OUTPUT_RATE;

/**
 * $0.066 — the same gross input and output with NO cache counts at all, so
 * every one of the 17,000 prompt tokens bills at the fresh-input rate.
 *
 * This is the twin that makes the whole spec a test of which BUCKET each count
 * landed in rather than of one rate: a build that read the cache counts but
 * billed them at the input rate, or one that ignored them entirely, produces
 * this number for the cached vector too.
 */
const UNCACHED_COST = GROSS_INPUT * INPUT_RATE + OUTPUT * OUTPUT_RATE;

/** $0.012 — what the two cache buckets leaving the input rate is worth. */
export const BEDROCK_CACHE_SAVING = UNCACHED_COST - CACHED_COST;

/** The vector the release added support for, and the one the UI half reads. */
export const BEDROCK_OTEL_GENAI_KEY = 'otel-genai-dotted';
/** Its no-cache twin — same gross input, no cache keys. */
export const BEDROCK_NO_CACHE_KEY = 'no-cache-twin';

export interface BedrockOtlpCacheSpanSeed {
  /** Stable, namespace-free handle a spec looks a vector up by. */
  key: string;
  name: string;
  /** The producer this spelling comes from, for assertion messages. */
  dialect: string;
  /** The `gen_ai.usage.*` attributes exported, without the namespace. */
  usageAttributes: Record<string, number>;
  /**
   * The WHOLE usage map as it must come back out of storage, after ingestion's
   * own rewrite.
   *
   * Asserted as an equality rather than a subset, for the reason
   * `cacheDialectSpans` gives: a key the write path renamed prices exactly like
   * a key the reader never looked at, and a subset check would pass over a
   * normalised duplicate stored beside each key.
   *
   * The rewrite itself differs per vector and is the interesting part.
   * `input_tokens`/`output_tokens` are renamed to `prompt_tokens`/
   * `completion_tokens` and a `total_tokens` is then derived from the pair;
   * `inputTokens` and `cacheReadInputTokens` match no rename and are stored
   * verbatim, which also means no total is derived for them.
   */
  storedUsage: Record<string, number>;
  /** The cost the shipped price table says this vector costs. Never sent. */
  expectedCost: number;
  /** The arithmetic behind `expectedCost`, for the assertion message. */
  workings: string;
}

export interface BedrockOtlpCacheSpansRef {
  traceId: string;
  spans: BedrockOtlpCacheSpanSeed[];
  freshInput: number;
  cacheRead: number;
  cacheWrite: number;
  output: number;
  grossInput: number;
  /** Sum of `expectedCost` across every vector — the trace's rolled-up total. */
  expectedTraceCost: number;
}

export interface BedrockOtlpCacheSpansFixtures {
  bedrockOtlpCacheSpans: BedrockOtlpCacheSpansRef;
}

/**
 * Four exports of one Bedrock usage, each naming the variant of
 * `BedrockConverseUsageFormat` it must land on.
 *
 * The two controls are not decoration. `otel_genai` is checked FIRST in the
 * variant list, and it matches on `input_tokens`/`prompt_tokens` — a name
 * `converse` shares — so the new variant can also capture spans the old one
 * used to serve. The camelCase and undotted-snake_case spellings are the two
 * shapes that would be captured, and they must still come out at the price they
 * came out at before:
 *
 *   otel-genai-dotted   otel_genai  the dotted cache keys, cache inside input
 *   no-cache-twin       totals_only no cache keys at all, so no cache rate
 *   converse-camelcase  converse    Bedrock Converse's own camelCase names
 *   undotted-snake      litellm     the same names with underscores
 *
 * The last is the one worth reading twice: ingestion renames `input_tokens` to
 * `prompt_tokens`, which removes the name `converse` matches on, so the span
 * resolves down the `litellm` variant instead. It prices identically — both
 * conventions report an input that EXCLUDES the cache — which is the point:
 * what must hold is the amount, not the route to it.
 */
const SPAN_SEEDS: Array<Omit<BedrockOtlpCacheSpanSeed, 'name'>> = [
  {
    key: BEDROCK_OTEL_GENAI_KEY,
    dialect: 'OTel GenAI — dotted cache keys, counted inside the input',
    usageAttributes: {
      // The gross prompt, cache included. No `total_tokens` is exported:
      // `cacheInsideInput` reads a reported total as evidence AGAINST the
      // cache being inside the input when the three add up separately, so a
      // total of 25,000 here would flip the variant's own convention and bill
      // the cache twice. Ingestion derives 18,000 from the pair it does get,
      // which is consistent with the cache being inside.
      input_tokens: GROSS_INPUT,
      'cache_read.input_tokens': CACHE_READ,
      'cache_creation.input_tokens': CACHE_WRITE,
      output_tokens: OUTPUT,
    },
    storedUsage: {
      prompt_tokens: GROSS_INPUT,
      completion_tokens: OUTPUT,
      total_tokens: GROSS_INPUT + OUTPUT,
      'cache_read.input_tokens': CACHE_READ,
      'cache_creation.input_tokens': CACHE_WRITE,
    },
    expectedCost: CACHED_COST,
    workings:
      '10,000 x $3/M in + 5,000 x $0.3/M cache read + 2,000 x $3.75/M cache write + ' +
      '1,000 x $15/M out — the two cache buckets SUBTRACTED from the 17,000 gross input',
  },
  {
    key: BEDROCK_NO_CACHE_KEY,
    dialect: 'the same gross input and output, with no cache keys at all',
    usageAttributes: {
      input_tokens: GROSS_INPUT,
      output_tokens: OUTPUT,
    },
    storedUsage: {
      prompt_tokens: GROSS_INPUT,
      completion_tokens: OUTPUT,
      total_tokens: GROSS_INPUT + OUTPUT,
    },
    expectedCost: UNCACHED_COST,
    workings: '17,000 x $3/M in + 1,000 x $15/M out — every prompt token at the fresh-input rate',
  },
  {
    key: 'converse-camelcase',
    dialect: "Bedrock Converse's own camelCase names, cache beside the input",
    usageAttributes: {
      inputTokens: FRESH_INPUT,
      cacheReadInputTokens: CACHE_READ,
      cacheWriteInputTokens: CACHE_WRITE,
      outputTokens: OUTPUT,
    },
    // Verbatim: none of these four matches a rename, so nothing is renamed and
    // no `total_tokens` is derived either (that derivation keys on the
    // post-rename `prompt_tokens`/`completion_tokens` pair).
    storedUsage: {
      inputTokens: FRESH_INPUT,
      cacheReadInputTokens: CACHE_READ,
      cacheWriteInputTokens: CACHE_WRITE,
      outputTokens: OUTPUT,
    },
    expectedCost: CACHED_COST,
    workings: 'the same four buckets, reported as Converse spells them — an input that EXCLUDES the cache',
  },
  {
    key: 'undotted-snake',
    dialect: 'the same names with underscores, as an InvokeModel body spells them',
    usageAttributes: {
      input_tokens: FRESH_INPUT,
      cache_read_input_tokens: CACHE_READ,
      cache_creation_input_tokens: CACHE_WRITE,
      output_tokens: OUTPUT,
    },
    storedUsage: {
      prompt_tokens: FRESH_INPUT,
      completion_tokens: OUTPUT,
      total_tokens: FRESH_INPUT + OUTPUT,
      cache_read_input_tokens: CACHE_READ,
      cache_creation_input_tokens: CACHE_WRITE,
    },
    expectedCost: CACHED_COST,
    workings: 'the same four buckets again, undotted — an input that EXCLUDES the cache',
  },
];

/**
 * One trace carrying four OTLP-ingested Bedrock LLM spans, exported through
 * `POST /v1/private/otel/v1/traces` with token counts and **no**
 * `gen_ai.usage.cost`, so the backend has to price each itself.
 *
 * Real OTLP ingestion rather than a REST span write, and there is no substitute:
 * `POST /v1/private/spans` takes `usage` as a literal map, which skips the
 * `gen_ai.usage.` prefix rule, the `input_tokens` → `prompt_tokens` rename and
 * the derived `total_tokens` — and all three are inputs to which variant the
 * usage then matches. A REST write would assert the price table and nothing
 * about the arm this release added.
 *
 * The trace is created first and handed to each export as `opik.trace_id`, the
 * way `cacheDialectSpans` does, so all four spans land on one trace and a single
 * `listSpanCosts({ traceId })` read covers them.
 *
 * Teardown deletes the trace, and with it its spans, from a `finally` that opens
 * the moment the id exists: every write runs BEFORE `use()`, so a failure in any
 * one would otherwise skip the only cleanup there is and leave priced spans
 * behind — which is exactly what poisons the next run's cost assertions.
 */
export const test = baseTest.extend<BedrockOtlpCacheSpansFixtures>({
  bedrockOtlpCacheSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const spans: BedrockOtlpCacheSpanSeed[] = SPAN_SEEDS.map((seed) => ({
      ...seed,
      name: `${testNamespace}-${seed.key}`,
    }));

    // Minted before any write, so the id teardown needs exists whatever the
    // writes do: a POST that commits server-side but loses its response would
    // otherwise leave a priced trace with nothing to delete it.
    const traceId = uuid7();
    const now = new Date();

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-bedrock-otlp-cache-trace`,
        source: 'sdk',
        input: { question: 'seeded Bedrock OTLP cache-rate resolution' },
        output: { answer: 'seeded Bedrock OTLP cache-rate resolution' },
        startTime: now,
        endTime: now,
      });

      const otlpSpans: OtelSpanSeed[] = spans.map((span) => {
        const attributes: Record<string, OtelAttributeValue> = {
          // `gen_ai.system` and not `gen_ai.provider.name`: the deprecated
          // attribute is the authoritative one, and `bedrock` is the provider
          // name the price row above is keyed on.
          'gen_ai.system': BEDROCK_CACHE_PROVIDER,
          'gen_ai.request.model': BEDROCK_CACHE_MODEL,
        };
        for (const [key, count] of Object.entries(span.usageAttributes)) {
          // Namespaced, because the `gen_ai.usage.` prefix rule is what carries
          // an attribute into the usage map at all — an unprefixed `inputTokens`
          // matches no rule and lands in the span's INPUT, leaving it unpriced.
          // Numbers, so they arrive as `intValue`: `extractUsageField` reads
          // `hasIntValue()` and skips a count that came as a string.
          attributes[`gen_ai.usage.${key}`] = count;
        }
        return { name: span.name, attributes };
      });

      await backendClient.postOtelSpans({
        projectName: project.name,
        opikTraceId: traceId,
        spans: otlpSpans,
      });

      const ref: BedrockOtlpCacheSpansRef = {
        traceId,
        spans,
        freshInput: FRESH_INPUT,
        cacheRead: CACHE_READ,
        cacheWrite: CACHE_WRITE,
        output: OUTPUT,
        grossInput: GROSS_INPUT,
        expectedTraceCost: spans.reduce((sum, span) => sum + span.expectedCost, 0),
      };

      await testInfo.attach('opik.bedrockOtlpCacheSpans', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      // Swallow-and-warn, never rethrow: a delete that fails here would replace
      // whichever seeding or assertion error actually broke the test.
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces([traceId]);
        } catch (err) {
          console.warn(
            `[bedrockOtlpCacheSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './genai-parts-thread.fixture';
