import { test as baseTest } from './otel-span-typing-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { OtelAttributeValue, OtelSpanSeed } from '../core/backend';

/**
 * The attribute, spelled exactly as `GenAIMappingRules` names it.
 *
 * Exported as a constant because the spec asserts something about this exact
 * string: there is also a `gen_ai.response` PREFIX rule that buckets anything
 * starting with it into the span's OUTPUT, so the exact rule winning is what
 * keeps a latency number out of the rendered answer. A spec that spelled the
 * key itself could not state that relationship.
 */
export const TTFT_ATTR = 'gen_ai.response.time_to_first_chunk';

export interface OtelTtftVector {
  /** Stable, namespace-free handle a spec looks a vector up by. */
  key: string;
  name: string;
  /** The attribute value as it goes on the wire. */
  value: OtelAttributeValue;
  /**
   * The milliseconds the span must store, or `null` when the value must be
   * SKIPPED.
   *
   * `null` means "no ttft on the span", which is a different answer from `0` —
   * and telling those two apart is most of this fixture's purpose, since one of
   * the valid vectors genuinely stores zero.
   */
  expectedMillis: number | null;
  /** What the value is, in one line — this is the assertion message. */
  rule: string;
}

export interface OtelTtftSpansRef {
  traceId: string;
  vectors: OtelTtftVector[];
  /** The one span that sends the attribute at all — the absence control. */
  controlName: string;
}

export interface OtelTtftSpansFixtures {
  otelTtftSpans: OtelTtftSpansRef;
}

/**
 * The attribute arrives in SECONDS and is stored in MILLISECONDS, and
 * everything the conversion cannot use is dropped without failing the export.
 *
 * Ten vectors, three valid and seven not. The invalid ones carry as much weight
 * as the valid ones: a bad attribute must leave the export at 200 and the span
 * stored, because the alternative — a 400 — drops a whole customer batch over
 * one malformed field. So each of the seven is asserted twice over: the span is
 * there, and it has no ttft.
 *
 * The three that are skipped for ARITHMETIC rather than for type are the ones
 * worth naming:
 *
 *  - `Infinity` passes the `>= 0` test and only becomes unusable after the
 *    multiply, so it is caught by the finiteness check at the end;
 *  - `NaN` fails `>= 0` (every comparison with NaN is false), which is the only
 *    reason it never reaches the multiply at all;
 *  - `1e306` is a perfectly finite double that OVERFLOWS once multiplied by
 *    1,000, so it is the vector that proves the finiteness check runs AFTER the
 *    conversion and not before it.
 *
 * And `"1.25"` as a string is the one that would be easiest to get wrong in the
 * lenient direction: it is a readable number, the value a loosely typed
 * exporter would send, and it must still be skipped — the `valueCase` switch
 * admits doubles and ints only.
 */
const TTFT_VECTORS: Array<Omit<OtelTtftVector, 'name'>> = [
  {
    key: 'double-fractional',
    value: { double: 1.25 },
    expectedMillis: 1_250,
    rule: '1.25 seconds is 1250 ms — the unit conversion itself',
  },
  {
    key: 'double-zero',
    value: { double: 0 },
    expectedMillis: 0,
    rule: 'zero seconds is a real measurement, kept rather than read as absent',
  },
  {
    key: 'int-two',
    value: 2,
    expectedMillis: 2_000,
    rule: 'an integer 2 is 2000 ms — the int branch converts like the double one',
  },
  {
    key: 'string-word',
    value: 'abc',
    expectedMillis: null,
    rule: 'a non-numeric string is not a measurement',
  },
  {
    key: 'string-number',
    value: '1.25',
    expectedMillis: null,
    rule: 'a NUMBER sent as a string is still skipped — only the int and double cases are read',
  },
  {
    key: 'double-negative',
    value: { double: -1 },
    expectedMillis: null,
    rule: 'a negative latency is impossible, so it is dropped rather than stored',
  },
  {
    key: 'double-infinity',
    value: { double: 'Infinity' },
    expectedMillis: null,
    rule: 'Infinity survives the >= 0 test and is caught by the finiteness check after the multiply',
  },
  {
    key: 'double-nan',
    value: { double: 'NaN' },
    expectedMillis: null,
    rule: 'NaN fails the >= 0 test, which is what keeps it out before any arithmetic',
  },
  {
    key: 'double-overflow',
    value: { double: 1e306 },
    expectedMillis: null,
    rule: '1e306 is finite until it is multiplied by 1000 — the check has to run after the conversion',
  },
  {
    key: 'bool-true',
    value: true,
    expectedMillis: null,
    rule: 'a boolean is not a number in any branch',
  },
];

/**
 * Eleven OTLP-ingested spans on one trace: ten carrying a
 * `gen_ai.response.time_to_first_chunk` value each, and one carrying none.
 *
 * The eleventh is the control the seven skip vectors are compared against.
 * "This span stored no ttft" is only evidence that the value was rejected if a
 * span that sent nothing stores the same thing — otherwise a build that had
 * stopped reading the attribute entirely would satisfy every skip assertion and
 * fail none of them.
 *
 * Every span also carries `gen_ai.request.model`, which types it `llm`: ttft is
 * a property of an inference call, and a `general` span would be a shape no
 * producer sends.
 *
 * One export for all eleven. They are independent spans and the batch is how a
 * real exporter sends them, which also makes the export's single 200 a
 * statement about the whole set — one span's bad attribute must not take the
 * other ten down with it.
 */
export const test = baseTest.extend<OtelTtftSpansFixtures>({
  otelTtftSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const vectors: OtelTtftVector[] = TTFT_VECTORS.map((vector) => ({
      ...vector,
      name: `${testNamespace}-${vector.key}`,
    }));
    const controlName = `${testNamespace}-no-attribute`;

    const traceId = uuid7();
    const now = new Date();

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-otel-ttft-trace`,
        source: 'sdk',
        input: { question: 'seeded OTLP time-to-first-chunk conversion' },
        output: { answer: 'seeded OTLP time-to-first-chunk conversion' },
        startTime: now,
        endTime: now,
      });

      const spans: OtelSpanSeed[] = [
        ...vectors.map((vector) => ({
          name: vector.name,
          attributes: {
            'gen_ai.request.model': 'gpt-4o-mini',
            [TTFT_ATTR]: vector.value,
          } satisfies Record<string, OtelAttributeValue>,
        })),
        {
          name: controlName,
          attributes: { 'gen_ai.request.model': 'gpt-4o-mini' },
        },
      ];

      await backendClient.postOtelSpans({
        projectName: project.name,
        opikTraceId: traceId,
        spans,
      });

      const ref: OtelTtftSpansRef = { traceId, vectors, controlName };

      await testInfo.attach('opik.otelTtftSpans', {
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
          console.warn(`[otelTtftSpans fixture] delete warning for trace ${traceId}:`, err);
        }
      }
    }
  },
});

export { expect } from './otel-span-typing-spans.fixture';
