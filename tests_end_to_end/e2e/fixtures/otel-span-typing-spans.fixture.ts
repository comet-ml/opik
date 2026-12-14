import { test as baseTest } from './bedrock-otlp-cache-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { OtelAttributeValue, OtelSpanSeed } from '../core/backend';

/** The attribute the GenAI semantic conventions carry the operation on. */
export const OPERATION_NAME_ATTR = 'gen_ai.operation.name';
/** Opik's own override, which beats whatever the operation implies. */
export const OPIK_SPAN_TYPE_ATTR = 'opik.span_type';

/**
 * An operation name that is NOT one of the nine the semconv map knows, used by
 * two vectors so that "a custom operation leaves the inferred type standing"
 * can be read off the pair.
 */
export const CUSTOM_OPERATION = 'summarize.document';

/**
 * The chat payload the decisive pair both carry, byte for byte.
 *
 * Sent as a JSON STRING, which is what an instrumentation puts on
 * `gen_ai.input.messages`: `extractToJsonColumn` re-parses a string that opens
 * with `[` or `{`, so the span's stored input ends up as `{messages: [...]}` —
 * the shape `detectLLMMessages` claims, and the precondition for the
 * Open-in-Playground door being offered at all.
 */
export const PAIR_MESSAGES = JSON.stringify([
  { role: 'user', content: 'Summarise the release notes in one sentence.' },
]);

/** Every span type the enum defines, in the order the spec reports them. */
export type ExpectedSpanType = 'llm' | 'tool' | 'general' | 'guardrail';

export interface OtelSpanTypeVector {
  /** Stable, namespace-free handle a spec looks a vector up by. */
  key: string;
  name: string;
  /** The OTLP attributes exported, verbatim. */
  attributes: Record<string, OtelAttributeValue>;
  /** The type the span must be STORED with. */
  expectedType: ExpectedSpanType;
  /** Why that type, in one line — this is the assertion message. */
  rule: string;
}

export interface OtelSpanTypePairRef {
  key: string;
  name: string;
  expectedType: ExpectedSpanType;
  /** Whether the span detail panel must offer Open in Playground. */
  offersPlayground: boolean;
}

export interface OtelSpanTypeSpansRef {
  /** The trace carrying the ten typing vectors. */
  traceId: string;
  vectors: OtelSpanTypeVector[];
  /** The trace carrying the two spans that differ ONLY in operation name. */
  pairTraceId: string;
  pair: OtelSpanTypePairRef[];
  /** The message payload both halves of the pair were seeded with. */
  pairMessages: string;
}

export interface OtelSpanTypeSpansFixtures {
  otelSpanTypeSpans: OtelSpanTypeSpansRef;
}

/**
 * Ten exports, one per rule in the typing chain, ordered so that each one
 * isolates a single decision.
 *
 * The chain runs: a mapping rule may set a type as the attributes are walked
 * (`gen_ai.request.model` and `gen_ai.system_instructions` both claim `llm`),
 * then a well-known `gen_ai.operation.name` overrides it, then an
 * `opik.span_type` the enum recognises overrides that. Each vector carries the
 * fewest attributes that reach the step it is about — a stray model attribute
 * would type half of them `llm` before the operation name was ever read, and
 * the set would stop discriminating.
 *
 * The two that matter most in practice:
 *
 *  - `op-invoke-agent-instructed` is the span that CHANGES type on upgrade. It
 *    carries `gen_ai.system_instructions`, whose rule claims `llm`, and before
 *    this release that is what it stored. It must now be `general` — the
 *    semconv position being that an agent invocation is not a model call even
 *    when it carries attributes that look like one.
 *  - `explicit-unknown` is the one a lenient read would get wrong in the
 *    opposite direction: an `opik.span_type` the enum has no constant for must
 *    be IGNORED, leaving the operation's own type, rather than falling through
 *    to `general` and silently retyping the span.
 */
const TYPING_VECTORS: Array<Omit<OtelSpanTypeVector, 'name'>> = [
  {
    key: 'op-chat',
    attributes: { [OPERATION_NAME_ATTR]: 'chat' },
    expectedType: 'llm',
    rule: "the well-known operation 'chat' is an inference call",
  },
  {
    key: 'op-execute-tool',
    attributes: { [OPERATION_NAME_ATTR]: 'execute_tool' },
    expectedType: 'tool',
    rule: "the well-known operation 'execute_tool' is a tool call",
  },
  {
    key: 'op-invoke-agent',
    attributes: { [OPERATION_NAME_ATTR]: 'invoke_agent' },
    expectedType: 'general',
    rule: "the well-known operation 'invoke_agent' is not a model call",
  },
  {
    key: 'op-invoke-agent-instructed',
    attributes: {
      [OPERATION_NAME_ATTR]: 'invoke_agent',
      // The rule for this attribute claims `llm`, and it is walked BEFORE the
      // operation name is applied. So this vector is the whole precedence
      // question in one span: it used to store `llm` and must now store
      // `general`.
      'gen_ai.system_instructions': 'Be brief.',
    },
    expectedType: 'general',
    rule: 'an invoke_agent span stays general even carrying gen_ai.system_instructions, whose own rule claims llm',
  },
  {
    key: 'op-custom-with-model',
    attributes: {
      [OPERATION_NAME_ATTR]: CUSTOM_OPERATION,
      // Its rule claims `llm`. A custom operation name resolves to no type at
      // all, so this inferred one must survive untouched.
      'gen_ai.request.model': 'gpt-4o-mini',
    },
    expectedType: 'llm',
    rule: 'a custom operation name resolves to no type, leaving the llm the model attribute inferred',
  },
  {
    key: 'op-custom-bare',
    attributes: { [OPERATION_NAME_ATTR]: CUSTOM_OPERATION },
    expectedType: 'general',
    rule: 'the same custom operation with nothing to infer from falls to the general default',
  },
  {
    key: 'explicit-llm-mixed-case',
    attributes: {
      [OPERATION_NAME_ATTR]: 'execute_tool',
      // Mixed case deliberately: `SpanType.fromString` matches ignoring case,
      // and a build that compared exactly would silently ignore this and leave
      // the span `tool` — which looks like a working explicit override until
      // someone capitalises their span type.
      [OPIK_SPAN_TYPE_ATTR]: 'LLM',
    },
    expectedType: 'llm',
    rule: 'an explicit opik.span_type beats the operation name, matched ignoring case',
  },
  {
    key: 'explicit-unknown',
    attributes: {
      [OPERATION_NAME_ATTR]: 'chat',
      [OPIK_SPAN_TYPE_ATTR]: 'wizard',
    },
    expectedType: 'llm',
    rule: 'an opik.span_type the enum does not know is ignored, and the operation type stands',
  },
  {
    key: 'explicit-guardrail',
    attributes: { [OPIK_SPAN_TYPE_ATTR]: 'guardrail' },
    expectedType: 'guardrail',
    rule: 'an explicit guardrail type is honoured with no operation name at all',
  },
  {
    key: 'explicit-tool-over-chat',
    attributes: {
      [OPERATION_NAME_ATTR]: 'chat',
      [OPIK_SPAN_TYPE_ATTR]: 'tool',
    },
    expectedType: 'tool',
    rule: 'an explicit tool type beats a chat operation that would otherwise be llm',
  },
];

/**
 * The pair whose only difference is the operation name — the half an API
 * assertion on `span.type` cannot reach.
 *
 * Both carry the IDENTICAL `gen_ai.input.messages`, so the `llm` one is offered
 * Open in Playground and the `general` one is not for one reason only: the type
 * the retyping decided. `canOpenSpanInPlayground` gates on `type === llm` AND
 * on the input parsing as messages, so a pair that differed in its payload
 * would leave both explanations open.
 */
const PAIR_VECTORS: Array<{
  key: string;
  operation: string;
  expectedType: ExpectedSpanType;
  offersPlayground: boolean;
}> = [
  { key: 'pair-chat-llm', operation: 'chat', expectedType: 'llm', offersPlayground: true },
  {
    key: 'pair-invoke-agent-general',
    operation: 'invoke_agent',
    expectedType: 'general',
    offersPlayground: false,
  },
];

/**
 * Twelve OTLP-ingested spans across two traces in one project: ten that pin the
 * typing chain, and two that differ only in operation name so the consequence
 * of being retyped can be read off the screen.
 *
 * Real OTLP ingestion is the only way to seed this at all — `POST
 * /v1/private/spans` takes `type` as a literal field, so a REST write would
 * assert the value it was handed. Both traces are created up front and torn
 * down together: every write runs BEFORE `use()`, so a failure in any one would
 * otherwise skip the only cleanup there is.
 *
 * One project for both traces, deliberately. The type-filter assertions below
 * are closed sets over the whole project, so the pair being in it is not noise
 * to be excluded — it is two more rows those sets have to account for, which is
 * a stronger statement than filtering it away would be.
 */
export const test = baseTest.extend<OtelSpanTypeSpansFixtures>({
  otelSpanTypeSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const vectors: OtelSpanTypeVector[] = TYPING_VECTORS.map((vector) => ({
      ...vector,
      name: `${testNamespace}-${vector.key}`,
    }));
    const pair: OtelSpanTypePairRef[] = PAIR_VECTORS.map((vector) => ({
      key: vector.key,
      name: `${testNamespace}-${vector.key}`,
      expectedType: vector.expectedType,
      offersPlayground: vector.offersPlayground,
    }));

    // Both minted before any write, so teardown has its ids whatever the writes
    // do: a POST that commits server-side but loses its response would
    // otherwise leave spans behind with nothing to delete them.
    const traceId = uuid7();
    const pairTraceId = uuid7();
    const now = new Date();

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-otel-span-typing-trace`,
        source: 'sdk',
        input: { question: 'seeded OTLP span typing' },
        output: { answer: 'seeded OTLP span typing' },
        startTime: now,
        endTime: now,
      });

      const typingSpans: OtelSpanSeed[] = vectors.map((vector) => ({
        name: vector.name,
        attributes: { ...vector.attributes },
      }));
      await backendClient.postOtelSpans({
        projectName: project.name,
        opikTraceId: traceId,
        spans: typingSpans,
      });

      await backendClient.createTraceWithSource({
        id: pairTraceId,
        projectName: project.name,
        name: `${testNamespace}-otel-span-typing-pair-trace`,
        source: 'sdk',
        input: { question: 'seeded OTLP span typing — the playground door' },
        output: { answer: 'seeded OTLP span typing — the playground door' },
        startTime: now,
        endTime: now,
      });

      const pairSpans: OtelSpanSeed[] = PAIR_VECTORS.map((vector) => ({
        name: `${testNamespace}-${vector.key}`,
        attributes: {
          [OPERATION_NAME_ATTR]: vector.operation,
          // The ONE attribute both halves share verbatim. Its own rule claims
          // `llm`; the operation name is what then takes the general one back.
          'gen_ai.input.messages': PAIR_MESSAGES,
        },
      }));
      await backendClient.postOtelSpans({
        projectName: project.name,
        opikTraceId: pairTraceId,
        spans: pairSpans,
      });

      const ref: OtelSpanTypeSpansRef = {
        traceId,
        vectors,
        pairTraceId,
        pair,
        pairMessages: PAIR_MESSAGES,
      };

      await testInfo.attach('opik.otelSpanTypeSpans', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      // Swallow-and-warn, never rethrow: a delete that fails here would replace
      // whichever seeding or assertion error actually broke the test.
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces([traceId, pairTraceId]);
        } catch (err) {
          console.warn('[otelSpanTypeSpans fixture] delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './bedrock-otlp-cache-spans.fixture';
