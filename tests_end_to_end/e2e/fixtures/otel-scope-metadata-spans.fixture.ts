import { test as baseTest } from './otel-resource-exclusion-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import type { OtelResourceSeed } from '../core/backend';

/** One instrumentation scope of the two-scope export, and the span sent under it. */
export interface OtelScopeRef {
  name: string;
  version: string;
  spanName: string;
}

export interface OtelResourceScopeSpansRef {
  /** The trace the export's root span minted, read back from the stored spans. */
  traceId: string;
  /**
   * The FIRST scope of the export, in wire order.
   *
   * Which one is first is the whole claim: `integration` is taken batch-wide
   * from the first scope the service encounters, while `otel.scope.name` is
   * written per scope. So the first scope's name must appear on BOTH spans as
   * `integration`, and on only its own span as `otel.scope.name`.
   */
  firstScope: OtelScopeRef;
  /**
   * The SECOND scope, whose span is the discriminator.
   *
   * That span must disagree with itself: `otel.scope.name` is its own scope and
   * `integration` is the other one's. A single-scope export cannot tell a
   * per-scope value from a batch-wide one at all, which is why this shape is
   * the only one that catches `otel.scope.*` regressing to batch-wide.
   */
  secondScope: OtelScopeRef;
  /** The resource attribute both scopes' spans must carry, being under one resource. */
  resourceKey: string;
  resourceValue: string;
  /** Every span name the export sends. */
  spanNames: string[];
}

export interface OtelResourceScopeSpansFixtures {
  otelResourceScopeSpans: OtelResourceScopeSpansRef;
}

/**
 * One OTLP export with ONE resource and TWO instrumentation scopes, one span
 * each, sharing one OTLP trace id (OPIK-9427 / opik#9949).
 *
 * The axis the change actually turns on. `OpenTelemetryServiceImpl` calls
 * `toMetadataAttributes(resourceAttributes, scopeSpans.getScope())` once PER
 * scopeSpans block, so `otel.scope.name` and `otel.scope.version` are per
 * scope — while `integration` is resolved for the whole batch from the first
 * scope, which is pre-existing behaviour this PR puts a contradicting value
 * next to.
 *
 * Deliberately API-only. The claim is about which value was STORED under which
 * key for which span, and the rendering of a metadata line is already asserted
 * by `otel-resource-attributes-metadata.spec.ts` over the same block — so
 * driving this through a browser would add a rendering failure mode to an
 * assertion about a mapping, and would let an API-level spec claim a UI
 * capability it never exercised.
 *
 * The second scope's span names the first's as its parent so the root — and so
 * the trace the service mints — is deterministic; see
 * `OtelResourceSpanSeed.parentName`.
 */
export const test = baseTest.extend<OtelResourceScopeSpansFixtures>({
  otelResourceScopeSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const firstScope: OtelScopeRef = {
      name: `${testNamespace}.scope.alpha`,
      version: '1.1.1',
      spanName: `${testNamespace}-alpha-span`,
    };
    const secondScope: OtelScopeRef = {
      name: `${testNamespace}.scope.beta`,
      version: '2.2.2',
      spanName: `${testNamespace}-beta-span`,
    };
    // The names and versions must differ in both fields, or "each span carries
    // its own" is satisfied by a build that wrote one scope's values to both.
    const resourceKey = 'service.name';
    const resourceValue = `${testNamespace}-two-scope-service`;
    const spanNames = [firstScope.spanName, secondScope.spanName];

    const resources: OtelResourceSeed[] = [
      {
        attributes: { [resourceKey]: resourceValue },
        scopes: [
          {
            name: firstScope.name,
            version: firstScope.version,
            spans: [{ name: firstScope.spanName }],
          },
          {
            name: secondScope.name,
            version: secondScope.version,
            spans: [{ name: secondScope.spanName, parentName: firstScope.spanName }],
          },
        ],
      },
    ];

    const { status, message } = await backendClient.postOtelResourceExport({
      projectNameHeader: project.name,
      resources,
    });
    if (status !== 200) {
      throw new Error(
        `otelResourceScopeSpans: the export was refused with ${status}: ${message}`,
      );
    }

    const stored = await backendClient.waitForNamedSpans({
      projectId: project.id,
      names: spanNames,
    });
    const root = stored.find((span) => span.name === firstScope.spanName);
    if (root === undefined || root.traceId === '') {
      throw new Error(
        `otelResourceScopeSpans: the root span '${firstScope.spanName}' stored no trace id, so ` +
          'the export minted no trace to assert on',
      );
    }
    const traceId = root.traceId;

    try {
      const ref: OtelResourceScopeSpansRef = {
        traceId,
        firstScope,
        secondScope,
        resourceKey,
        resourceValue,
        spanNames,
      };

      await testInfo.attach('opik.otelResourceScopeSpans', {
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
            `[otelResourceScopeSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './otel-resource-exclusion-spans.fixture';
