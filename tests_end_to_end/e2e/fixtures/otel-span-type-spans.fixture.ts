import { test as baseTest } from './span-cost-reprice-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { OtelSpanSeed, TrackedSpanRef } from '../core/backend';

/**
 * One vector: what the span sent as `opik.span_type`, and the type it must end
 * up stored as.
 *
 * `attributeValue: null` is the control — a span with NO `opik.span_type`
 * attribute at all. Distinct from `''`, which is a span that sent the attribute
 * blank, and the two have the same expected answer for different reasons
 * (nothing to override with, versus `StringUtils.isNotBlank` rejecting it). A
 * seed that collapsed them into one could not tell a build that had stopped
 * reading the attribute from one that had started trusting a blank.
 */
export interface OtelSpanTypeVector {
  /** Stable handle a test names the vector by. */
  key: string;
  /** The namespaced span name, as it is exported and as the page renders it. */
  name: string;
  /** What `opik.span_type` carried, or `null` for "the attribute was absent". */
  attributeValue: string | null;
  /** The `type` the stored span must report, and the Type column must render. */
  expectedType: 'llm' | 'tool' | 'guardrail' | 'general';
  /** Why, in one sentence, for the failure message. */
  workings: string;
}

export interface OtelSpanTypeSpansRef {
  /** The project the export was routed into — the run-prefixed one. */
  projectId: string;
  projectName: string;
  /** The Opik trace every span of the export was attached to. */
  traceId: string;
  vectors: OtelSpanTypeVector[];
  /** The stored spans, by vector key, as the seed read them back. */
  spansByKey: Record<string, TrackedSpanRef>;
  /** The model every span reports, so the inferred type is `llm` for all of them. */
  model: string;
  /** The attribute under test, spelled once. */
  attributeKey: string;
  /** The Logs preset the rows are read under; the export is written at `now`. */
  timeRangePreset: string;
}

export interface OtelSpanTypeSpansFixtures {
  otelSpanTypeSpans: OtelSpanTypeSpansRef;
}

/** The attribute whose override is the whole subject (OPIK-9428 / opik#9962). */
const SPAN_TYPE_ATTR = 'opik.span_type';

/**
 * The model and provider every span reports.
 *
 * Present on every vector, including the ones that override: that is what makes
 * the INFERRED type `llm` for all seven, so each vector's answer is attributable
 * to its `opik.span_type` alone. `gen_ai.request.model` and `gen_ai.system` are
 * the two GenAI rules that carry `spanType(SpanType.llm)`, and
 * `enrichSpanWithAttributes` applies a rule's type as it walks the attributes —
 * so without them a vector expecting `llm` would be asserting the builder's
 * `general` default instead.
 */
const MODEL = 'gpt-4o-mini';
const PROVIDER = 'openai';
const PROMPT_TOKENS = 11;
const COMPLETION_TOKENS = 7;

/**
 * The seven vectors, every spelling the override has to handle.
 *
 * Three of them are `tool` spelled differently, which is the point:
 * `SpanType.fromString` compares with `equalsIgnoreCase` after a `strip()`, so
 * lower-case, upper-case and space-padded mixed case are three independent ways
 * for that to be got wrong — and each one is a spelling a real instrumentation
 * emits. `guardrail` is here because it is the one enum member the Type
 * quick-filter does not always offer (it is gated on the guardrails toggle),
 * so a build that resolved the override off the FILTER's option list rather
 * than off the enum would store it wrong.
 *
 * The last three must all come back `llm`, and they are three different reasons
 * for that: a value outside the enum (`fromString` answers null and the
 * inference stands), a blank value (`extractStringAttribute` filters it out
 * before the enum is consulted), and no attribute at all. Reading as `general`
 * instead would mean the override had cleared the inferred type on its way to
 * deciding not to change it.
 */
const VECTORS: ReadonlyArray<Omit<OtelSpanTypeVector, 'name'>> = [
  {
    key: 'lower-tool',
    attributeValue: 'tool',
    expectedType: 'tool',
    workings: `${SPAN_TYPE_ATTR}='tool' overrides the inferred llm exactly`,
  },
  {
    key: 'upper-tool',
    attributeValue: 'TOOL',
    expectedType: 'tool',
    workings: "'TOOL' matches the enum case-insensitively (equalsIgnoreCase)",
  },
  {
    key: 'padded-mixed-tool',
    attributeValue: ' ToOl ',
    expectedType: 'tool',
    workings: "' ToOl ' is stripped and then matched case-insensitively",
  },
  {
    key: 'guardrail',
    attributeValue: 'guardrail',
    expectedType: 'guardrail',
    workings:
      "'guardrail' is a member of the enum like any other, and must resolve whether or not " +
      'the guardrails feature toggle offers it as a filter option',
  },
  {
    key: 'bogus',
    attributeValue: 'definitely-not-a-span-type',
    expectedType: 'llm',
    workings:
      'a value outside the enum makes fromString answer null, so the inferred llm stands — a ' +
      'span must not be retyped to the builder default by an override that failed to resolve',
  },
  {
    key: 'blank',
    attributeValue: '',
    expectedType: 'llm',
    workings:
      'a blank value is dropped by extractStringAttribute before the enum is consulted, so the ' +
      'inferred llm stands',
  },
  {
    key: 'absent',
    attributeValue: null,
    expectedType: 'llm',
    workings:
      'no opik.span_type attribute at all — the control, and the only vector that shows the ' +
      'inference itself still works',
  },
];

/** The Logs preset the rows are read under; the export is written at `now`. */
const TIME_RANGE_PRESET = 'past7days';

/**
 * One OTLP export of seven spans into a run-prefixed project, differing only in
 * what each sends as `opik.span_type`.
 *
 * ONE export, not seven. `toMetadataAttributes` and the attribute walk run per
 * span, but a batch is what a real exporter sends, and a per-span export would
 * make "the override is per span" an untested assumption: a build that applied
 * the first span's override to the whole batch would pass seven single-span
 * exports and fail this one.
 *
 * `postOtelSpans` rather than `postOtelExport`: the spans attach to a trace this
 * fixture mints (`opik.trace_id`), so the seed can read them back by trace and
 * the UI half can open them by id without re-deriving the UUID the service
 * would have minted. Routing is not the subject here — `otel-project-routing`
 * is where that lives — so taking the simpler exporter is deliberate.
 *
 * The seed reads every span back and hands them over, because two of the
 * spec's claims are about fields the listing is the only source for (`input`,
 * `metadata`), and because `waitForNamedSpans` waiting for ALL seven is what
 * keeps the assertions from racing an export whose spans became queryable one
 * at a time.
 *
 * Teardown deletes the trace, and with it its spans.
 */
export const test = baseTest.extend<OtelSpanTypeSpansFixtures>({
  otelSpanTypeSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const vectors: OtelSpanTypeVector[] = VECTORS.map((vector) => ({
      ...vector,
      name: `${testNamespace}-${vector.key}`,
    }));

    const traceId = uuid7();
    const now = new Date();

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-otel-span-type-trace`,
        source: 'sdk',
        input: { question: 'seeded otel span type override' },
        output: { answer: 'seeded otel span type override' },
        startTime: now,
        endTime: now,
      });

      const spans: OtelSpanSeed[] = vectors.map((vector) => ({
        name: vector.name,
        attributes: {
          // The inference inputs, identical on every span. See MODEL.
          'gen_ai.request.model': MODEL,
          'gen_ai.system': PROVIDER,
          'gen_ai.usage.input_tokens': PROMPT_TOKENS,
          'gen_ai.usage.output_tokens': COMPLETION_TOKENS,
          // Spread, not a conditional value: `absent` must send no key at all,
          // which is a different export from one sending the key empty.
          ...(vector.attributeValue === null
            ? {}
            : { [SPAN_TYPE_ATTR]: vector.attributeValue }),
        },
      }));

      await backendClient.postOtelSpans({
        projectName: project.name,
        opikTraceId: traceId,
        spans,
      });

      const stored = await backendClient.waitForNamedSpans({
        projectId: project.id,
        names: vectors.map((v) => v.name),
        timeoutMs: 120_000,
      });
      const byName = new Map(stored.map((span) => [span.name, span]));
      const spansByKey: Record<string, TrackedSpanRef> = {};
      for (const vector of vectors) {
        const span = byName.get(vector.name);
        if (span === undefined) {
          // Unreachable while `waitForNamedSpans` returns every name it was
          // given — kept as a sentence rather than a `!`, so a change to that
          // contract surfaces here instead of as an undefined field later.
          throw new Error(
            `[otelSpanTypeSpans fixture] the '${vector.key}' span ${vector.name} is missing from ` +
              'the spans the export landed, so nothing about its type can be observed',
          );
        }
        spansByKey[vector.key] = span;
      }

      const ref: OtelSpanTypeSpansRef = {
        projectId: project.id,
        projectName: project.name,
        traceId,
        vectors,
        spansByKey,
        model: MODEL,
        attributeKey: SPAN_TYPE_ATTR,
        timeRangePreset: TIME_RANGE_PRESET,
      };

      await testInfo.attach('opik.otelSpanTypeSpans', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces([traceId]);
        } catch (err) {
          console.warn(`[otelSpanTypeSpans fixture] delete warning for trace ${traceId}:`, err);
        }
      }
    }
  },
});

export { expect } from './span-cost-reprice-spans.fixture';
