import { test as baseTest } from './suite-sidebar-conversation.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { OtelAnyValue, OtelSpanSeed } from '../core/backend';

/**
 * One GenAI-semconv conversation turn, as the spec-compliant
 * `gen_ai.{input,output}.messages` shape: a role and a list of typed parts.
 *
 * This is the shape opik#9911 exists for. An OTLP sender following the GenAI
 * semantic conventions puts it on the wire as an ARRAY of KVLISTs, which the
 * pre-9911 mapper read with `getStringValue()` — so every message collapsed to
 * the empty string and the span stored `{"messages":[""]}`.
 */
export interface OtelStructuredMessage {
  role: 'user' | 'assistant';
  parts: Array<{ type: 'text'; content: string }>;
}

/**
 * The LOGICAL payload both seeded spans carry, stated once.
 *
 * Stated once and encoded twice is the whole design of this fixture. The claim
 * under test is that two exports — one using the structured `AnyValue` cases,
 * one using the JSON-string case the mapper already handled — store the same
 * thing; if each span's expectation were written out separately, the two could
 * drift in the fixture and the equality assertion would be comparing the
 * fixture against itself.
 *
 * Every string is namespaced by the run, so the Details-tab markers are unique
 * to this test and cannot be satisfied by a payload left behind by another.
 */
export interface OtelStructuredPayload {
  /** What the span's `input` must be, whole. */
  input: { messages: OtelStructuredMessage[] };
  /** What the span's `output` must be, whole. */
  output: { messages: OtelStructuredMessage[] };
  /**
   * What the span's `metadata` must be, whole.
   *
   * `mixed` is the array whose elements must each keep their own JSON type —
   * the pre-9911 `[""]`-per-element failure. `bytes` is the base64 a
   * `bytesValue` must store as (and the key the old `default` branch dropped
   * outright). `nested` is a TOP-LEVEL kvlist, which that same branch dropped.
   */
  metadata: {
    mixed: Array<number | boolean | string>;
    bytes: string;
    nested: { a: number; b: { c: string } };
  };
  /** The exact payload `metadata.bytes` must base64-decode back to. */
  bytesPlaintext: string;
}

export interface OtelStructuredAttributeSpansRef {
  /** The Opik trace both spans were attached to via `opik.trace_id`. */
  traceId: string;
  /**
   * The span that sent the payload using the structured `AnyValue` cases —
   * `arrayValue`, `kvlistValue`, `bytesValue`. The subject.
   */
  structuredSpanName: string;
  /**
   * The span that sent the SAME payload as JSON-serialised `stringValue`
   * attributes — the pre-existing `STRING_VALUE` branch opik#9911 does not
   * touch.
   *
   * Not decoration. It is what makes a stored-value assertion a claim about the
   * new mapping rather than about the price of JSON: the two spans must store
   * byte-identical payloads, so a mapping that quietly re-encoded (an int as
   * `"7"`, a kvlist as an array of pairs, bytes as a hex string) fails against a
   * branch nobody changed, instead of against this fixture's own idea of
   * correct. It is also the control for the UI half — if the Details tab
   * renders the two differently, the difference is the new encoding's.
   */
  controlSpanName: string;
  payload: OtelStructuredPayload;
}

export interface OtelStructuredAttributeSpansFixtures {
  otelStructuredAttributeSpans: OtelStructuredAttributeSpansRef;
}

/**
 * The four scalar JSON types an OTLP `AnyValue` can carry, as the structured
 * encoding spells them, recursing through arrays and objects.
 *
 * One encoder over the logical payload rather than a hand-written literal per
 * attribute: a hand-written `arrayValue` is 12 lines of punctuation in which a
 * `boolValue` typed as a `stringValue` is invisible, and that typo is exactly
 * the failure the spec is trying to observe in the BACKEND.
 *
 * An integer becomes `intValue` and a non-integer `doubleValue`, which is the
 * distinction proto3 draws and the one the backend's `toJsonNode` switches on.
 * `intValue` carries a string because proto3 JSON represents int64 that way;
 * `doubleValue` carries a number because proto3 JSON represents `double` that
 * way. Both land as JSON numbers in storage, which is why the stringified
 * control can match them at all.
 *
 * `bytesValue` is deliberately NOT reachable from here: nothing about a JS
 * string says "these are bytes", so the one `bytesValue` attribute is stated at
 * its call site where the intent is visible.
 */
function toStructuredAnyValue(value: unknown): OtelAnyValue {
  if (typeof value === 'string') return { stringValue: value };
  if (typeof value === 'boolean') return { boolValue: value };
  if (typeof value === 'number') {
    return Number.isInteger(value)
      ? { intValue: String(value) }
      : { doubleValue: value };
  }
  if (Array.isArray(value)) {
    return { arrayValue: { values: value.map(toStructuredAnyValue) } };
  }
  if (value !== null && typeof value === 'object') {
    return {
      kvlistValue: {
        values: Object.entries(value as Record<string, unknown>).map(([key, entry]) => ({
          key,
          value: toStructuredAnyValue(entry),
        })),
      },
    };
  }
  throw new Error(
    `toStructuredAnyValue: no OTLP AnyValue case for ${value === null ? 'null' : typeof value} — ` +
      'the payload must be expressible in both encodings or the two spans are not comparable',
  );
}

/**
 * One Opik trace carrying two spans written through the OTLP ingestion
 * endpoint: the same logical payload in the structured encoding and in the
 * JSON-string one.
 *
 * `postOtelSpans` rather than `postOtelExport`, and a caller-minted trace
 * handed over as `opik.trace_id`, for the reasons the alias fixture beside this
 * one gives: the spans can then be read back by trace id and opened in the
 * panel by id, and a seed that failed to land surfaces as an empty read against
 * a trace that provably exists rather than as a lookup for a UUID the spec
 * would have had to re-derive. Which project an export routes to is a different
 * question, covered by `traces.otel-project-routing`.
 *
 * No `scopeName`: the service maps a recognised scope onto
 * `metadata.integration`, which would add a key to the metadata both spans are
 * asserted on WHOLE. Leaving it unset keeps the stored metadata exactly the
 * three attributes seeded here, so a leaked key fails.
 *
 * Teardown deletes the trace, and with it both spans, from a `finally` that
 * opens the moment the trace exists — the export runs before `use()`, so a
 * failure there would otherwise skip the only cleanup. Spans do NOT cascade
 * from a project delete and the run-prefix sweep in `global-teardown.ts` does
 * not know about them, so the trace delete is what actually cleans up.
 */
export const test = baseTest.extend<OtelStructuredAttributeSpansFixtures>({
  otelStructuredAttributeSpans: async (
    { backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const bytesPlaintext = `${testNamespace}-bytes-payload`;
    const payload: OtelStructuredPayload = {
      input: {
        messages: [
          {
            role: 'user',
            parts: [{ type: 'text', content: `${testNamespace} what is the capital of France?` }],
          },
        ],
      },
      output: {
        messages: [
          {
            role: 'assistant',
            parts: [
              { type: 'text', content: `${testNamespace} The capital of France is Paris.` },
            ],
          },
        ],
      },
      metadata: {
        // One element per JSON scalar type, in one array. Pre-9911 every
        // element of ANY array was read with `getStringValue()`, so all four
        // arrived as `""` — which is why a single-type array would be a weaker
        // seed than this one: it could not tell "the elements are converted"
        // from "the elements happen to be strings".
        mixed: [7, true, 0.5, `${testNamespace}-text`],
        bytes: Buffer.from(bytesPlaintext, 'utf8').toString('base64'),
        nested: { a: 1, b: { c: `${testNamespace}-deep` } },
      },
      bytesPlaintext,
    };

    const structuredSpanName = `${testNamespace}-otel-structured`;
    const controlSpanName = `${testNamespace}-otel-stringified`;

    const traceId = uuid7();
    await backendClient.createTraceWithSource({
      id: traceId,
      projectName: project.name,
      name: `${testNamespace}-otel-structured-trace`,
      source: 'sdk',
      input: { question: 'seeded otel structured attribute values' },
      output: { answer: 'seeded otel structured attribute values' },
    });

    try {
      const spans: OtelSpanSeed[] = [
        {
          name: structuredSpanName,
          // Nothing scalar: every attribute of this span is one of the three
          // structured cases, which is what makes it the subject.
          attributes: {},
          anyValueAttributes: {
            // `gen_ai.input.` / `gen_ai.output.` are PREFIX rules, so the
            // stripped suffix `messages` is the key the value lands under —
            // `input` becomes `{"messages": …}`. They also carry
            // `spanType(SpanType.llm)`, which is what types both spans `llm`.
            'gen_ai.input.messages': toStructuredAnyValue(payload.input.messages),
            'gen_ai.output.messages': toStructuredAnyValue(payload.output.messages),
            'opik.metadata.mixed': toStructuredAnyValue(payload.metadata.mixed),
            // The one attribute the encoder cannot produce: a JS string says
            // nothing about being bytes. base64 on the wire because proto3 JSON
            // encodes `bytes` that way, and base64 in storage because the
            // backend re-encodes what it decoded.
            'opik.metadata.bytes': { bytesValue: payload.metadata.bytes },
            'opik.metadata.nested': toStructuredAnyValue(payload.metadata.nested),
          },
        },
        {
          name: controlSpanName,
          // All four through `stringValue`, which `extractToJsonColumn` parses
          // when it starts with `"`, `[` or `{` — the branch opik#9911 leaves
          // alone.
          attributes: {
            'gen_ai.input.messages': JSON.stringify(payload.input.messages),
            'gen_ai.output.messages': JSON.stringify(payload.output.messages),
            'opik.metadata.mixed': JSON.stringify(payload.metadata.mixed),
            // The base64 BARE, not JSON-quoted. The stored value has to be the
            // base64 text, and base64's alphabet starts with none of the three
            // characters that trigger the JSON branch, so a bare string is
            // stored verbatim. `JSON.stringify` would reach the same text only
            // by way of a double-parse the mapper warns about — a control should
            // take the plain path, not the one with a `catch` in it.
            'opik.metadata.bytes': payload.metadata.bytes,
            'opik.metadata.nested': JSON.stringify(payload.metadata.nested),
          },
        },
      ];

      await backendClient.postOtelSpans({
        projectName: project.name,
        opikTraceId: traceId,
        spans,
      });

      const ref: OtelStructuredAttributeSpansRef = {
        traceId,
        structuredSpanName,
        controlSpanName,
        payload,
      };

      await testInfo.attach('opik.otelStructuredAttributeSpans', {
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
            `[otelStructuredAttributeSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './suite-sidebar-conversation.fixture';
