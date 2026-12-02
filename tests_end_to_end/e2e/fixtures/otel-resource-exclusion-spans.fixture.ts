import { test as baseTest } from './otel-resource-metadata-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import type { OtelResourceSeed } from '../core/backend';

/**
 * A span of the exclusion export, and what it must have been processed into.
 *
 * `type`, `model` and `provider` are stated per span rather than asserted in
 * the spec from memory because they are the whole point: the resource
 * attributes this fixture sends are chosen so that a LEAK would change exactly
 * these three fields. The expectation and the seed therefore have to be read
 * side by side.
 */
export interface OtelExclusionSpanRef {
  name: string;
  /** `llm` or `general` — what a leaked `gen_ai.operation.name` would change. */
  type: string;
  /** `null` for a span carrying no model attribute of its own. */
  model: string | null;
  /** `null`, or the Google variant a leaked `server.address` would change. */
  provider: string | null;
  /** Exactly the metadata this span must carry. */
  metadata: Record<string, string | number>;
}

export interface OtelResourceExclusionSpansRef {
  /** The trace the export's root span minted, read back from the stored spans. */
  traceId: string;
  /** The project the RESOURCE's `opik.project_name` routed the export into. */
  routedProjectName: string;
  routedProjectId: string;
  /**
   * The project named in the `projectName` HEADER, which the resource attribute
   * out-ranks.
   *
   * Asserted never to have been created. `opik.project_name` is on the skip
   * list as an `opik.*` key, so it must still ROUTE while not being copied —
   * two independent facts about the same attribute, and a build that stopped
   * reading it at all would satisfy the metadata half perfectly.
   */
  headerProjectName: string;
  /** The parentless span: no attributes of its own at all. */
  rootSpan: OtelExclusionSpanRef;
  /**
   * An LLM child, typed and priced from its OWN `gen_ai.*` attributes.
   *
   * The sharp half. Both excluded resource attributes are chosen to be
   * observable here rather than merely absent: a leaked
   * `gen_ai.operation.name=invoke_agent` retypes this span `general`, and a
   * leaked `server.address` ending in the Vertex marker flips its provider from
   * `google_ai` to `google_vertexai`, which is a different price table. So the
   * exclusion is asserted as an either/or on a processed field, not only as a
   * missing metadata key.
   */
  llmSpan: OtelExclusionSpanRef;
  /**
   * The same two attributes sent at SPAN level, where they are meant to apply.
   *
   * The positive control, and what makes every absence above mean something.
   * Without it, "no leak" is equally satisfied by a build that ignores these
   * attributes everywhere — including where a user needs them — and the spec
   * would pass while the feature it is guarding had been removed.
   */
  decoySpan: OtelExclusionSpanRef;
  /** The one resource attribute that IS copied, present on every span. */
  controlKey: string;
  controlValue: string;
  /**
   * The resource attribute keys that must reach no span's metadata, and the
   * values they were sent with.
   *
   * The values are carried so the spec can assert no excluded VALUE survived
   * under ANY key — a copy that renamed a key on its way through would leave
   * every by-key assertion green.
   */
  excludedAttributes: Record<string, string>;
  /** Every span name the export sends. */
  spanNames: string[];
}

export interface OtelResourceExclusionSpansFixtures {
  otelResourceExclusionSpans: OtelResourceExclusionSpansRef;
}

/** The Vertex AI host marker `GoogleProviderResolver` keys `google_vertexai` on. */
const VERTEX_HOST_SUFFIX = '-aiplatform.googleapis.com';

/**
 * One OTLP export whose RESOURCE carries every attribute Opik acts on, plus one
 * it merely stores (OPIK-9427 / opik#9949).
 *
 * This is the half of #9949 with the worst failure mode. A resource attribute
 * is set once for a whole process, so a leak does not affect one span — it
 * retypes, re-prices or re-threads EVERY span of that service, silently and
 * plausibly. `isCopiedResourceAttribute` is what prevents it, by copying only
 * keys that contain a dot, are outside the `opik.` prefix, and are not in
 * `RESOURCE_SKIPPED_METADATA_KEYS`.
 *
 * The excluded attributes are chosen to cover all three of those rules at once:
 *
 *  - `thread_id`, `model`, `cipx`, `integration` — FLAT keys, excluded by the
 *    namespace rule. `thread_id` is the one with a visible second effect: the
 *    service reads it out of the ROOT span's metadata to route the trace into a
 *    thread, so a leak moves every trace of the service into a thread nobody
 *    named.
 *  - `opik.project_name`, `opik.metadata.team` — the `opik.` prefix.
 *    `opik.project_name` must still ROUTE the export, which is asserted
 *    separately; `opik.metadata.team` is the one a reader is most likely to
 *    expect to be copied, since that prefix is exactly how a SPAN writes
 *    metadata.
 *  - `server.address`, `gen_ai.operation.name`, `opentelemetry.events` —
 *    dotted, outside `opik.`, and on the explicit skip list. These are the ones
 *    the namespace rule alone would let through.
 *
 * `service.name` is sent in the same export as the control, so every absence is
 * read against a copy that provably happened: an export whose metadata came
 * back empty would fail here rather than satisfying eight absence checks.
 *
 * The decoy span sends the two most dangerous of them at SPAN level, where they
 * are legitimate — which is what turns each absence from "this build ignores
 * the attribute" into "this build honours it at the level that means it, and
 * only there".
 */
export const test = baseTest.extend<OtelResourceExclusionSpansFixtures>({
  otelResourceExclusionSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const scopeName = `${testNamespace}.exclusions`;
    const scopeVersion = '1.4.0';

    // The resource attribute that IS copied — dotted, outside `opik.`, not on
    // the skip list. Every assertion about an absence is read against this.
    const controlKey = 'service.name';
    const controlValue = `${testNamespace}-exclusion-control`;

    // Routed by the RESOURCE attribute, which out-ranks the header below.
    const routedProjectName = project.name;
    const headerProjectName = `${testNamespace}-header-never-created`;

    const vertexHost = `${testNamespace}${VERTEX_HOST_SUFFIX}`;
    const excludedAttributes: Record<string, string> = {
      thread_id: `${testNamespace}-leaked-thread`,
      model: `${testNamespace}-leaked-model`,
      cipx: `${testNamespace}-leaked-cipx`,
      integration: `${testNamespace}-leaked-integration`,
      'gen_ai.operation.name': 'invoke_agent',
      'server.address': vertexHost,
      'opentelemetry.events': `${testNamespace}-leaked-events`,
      'opik.metadata.team': `${testNamespace}-leaked-team`,
    };

    const llmModel = 'gemini-2.0-flash';

    // What every span of this export must carry, and nothing else. `provider`
    // is written into metadata by Opik itself for a span whose provider it
    // resolved, which is why only the two LLM spans list it.
    const sharedMetadata = {
      [controlKey]: controlValue,
      'otel.scope.name': scopeName,
      'otel.scope.version': scopeVersion,
      integration: scopeName,
    } satisfies Record<string, string | number>;

    const rootSpanName = `${testNamespace}-plain-root`;
    const llmSpanName = `${testNamespace}-llm-child`;
    const decoySpanName = `${testNamespace}-span-level-decoy`;
    const spanNames = [rootSpanName, llmSpanName, decoySpanName];

    const rootSpan: OtelExclusionSpanRef = {
      name: rootSpanName,
      type: 'general',
      model: null,
      provider: null,
      metadata: { ...sharedMetadata },
    };
    const llmSpan: OtelExclusionSpanRef = {
      name: llmSpanName,
      type: 'llm',
      model: llmModel,
      // `gcp.gen_ai` is AMBIGUOUS between Vertex AI and the Gemini API, and
      // `GoogleProviderResolver` picks between them on `server.address` alone —
      // defaulting to `google_ai` when it finds none. That default is only
      // meaningful beside the decoy, which finds one.
      provider: 'google_ai',
      metadata: { ...sharedMetadata, provider: 'google_ai' },
    };
    const decoySpan: OtelExclusionSpanRef = {
      name: decoySpanName,
      // Retyped from `llm` to `general` by its own `gen_ai.operation.name`,
      // even though it carries the same two `gen_ai.*` attributes as the span
      // above. That difference is the proof the attribute is read at all.
      type: 'general',
      model: llmModel,
      provider: 'google_vertexai',
      metadata: {
        ...sharedMetadata,
        provider: 'google_vertexai',
        // Both land in the decoy's own metadata, which is correct: a SPAN
        // attribute Opik acts on is also stored. Listing them pins that the
        // exclusion is about the resource level and not about the keys.
        'gen_ai.operation.name': 'invoke_agent',
        'server.address': vertexHost,
      },
    };

    const resources: OtelResourceSeed[] = [
      {
        attributes: {
          [controlKey]: controlValue,
          'opik.project_name': routedProjectName,
          ...excludedAttributes,
        },
        scopes: [
          {
            name: scopeName,
            version: scopeVersion,
            spans: [
              { name: rootSpanName },
              {
                name: llmSpanName,
                parentName: rootSpanName,
                attributes: {
                  'gen_ai.system': 'gcp.gen_ai',
                  'gen_ai.request.model': llmModel,
                },
              },
              {
                name: decoySpanName,
                parentName: rootSpanName,
                attributes: {
                  'gen_ai.system': 'gcp.gen_ai',
                  'gen_ai.request.model': llmModel,
                  'gen_ai.operation.name': excludedAttributes['gen_ai.operation.name'],
                  'server.address': excludedAttributes['server.address'],
                },
              },
            ],
          },
        ],
      },
    ];

    const { status, message } = await backendClient.postOtelResourceExport({
      projectNameHeader: headerProjectName,
      resources,
    });
    if (status !== 200) {
      throw new Error(
        `otelResourceExclusionSpans: the export was refused with ${status}: ${message}`,
      );
    }

    const stored = await backendClient.waitForNamedSpans({
      projectId: project.id,
      names: spanNames,
    });
    const root = stored.find((span) => span.name === rootSpanName);
    if (root === undefined || root.traceId === '') {
      throw new Error(
        `otelResourceExclusionSpans: the root span '${rootSpanName}' stored no trace id, so the ` +
          'export minted no trace to assert on',
      );
    }
    const traceId = root.traceId;

    try {
      const ref: OtelResourceExclusionSpansRef = {
        traceId,
        routedProjectName,
        routedProjectId: project.id,
        headerProjectName,
        rootSpan,
        llmSpan,
        decoySpan,
        controlKey,
        controlValue,
        excludedAttributes,
        spanNames,
      };

      await testInfo.attach('opik.otelResourceExclusionSpans', {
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
            `[otelResourceExclusionSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './otel-resource-metadata-spans.fixture';
