import { test as baseTest } from './span-cost-merge-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import type { OtelResourceSeed } from '../core/backend';

/**
 * The metadata one span of the export must carry, WHOLE.
 *
 * A number is a number: `host.count` is exported as an OTLP `intValue` and must
 * be stored as the JSON integer `7`, not the string `"7"`. The resource copy
 * preserves the `AnyValue` it was sent (`attribute.toBuilder().setKey(…)` keeps
 * the value untouched), so a copy that re-encoded through text would be a real
 * regression and `toEqual` is what sees it.
 */
export type OtelResourceMetadata = Record<string, string | number>;

export interface OtelResourceMetadataSpansRef {
  /**
   * The trace the SERVICE minted from the root span, read back from the stored
   * spans rather than re-derived.
   *
   * No `opik.trace_id` is sent, because the claim includes what the root span
   * handed up to its trace — a caller-attached trace would bypass that copy
   * entirely. `convertOtelIdToUUIDv7` is reproducible in principle, but a
   * fixture that re-implemented it would be asserting against its own copy of
   * the server's arithmetic; reading it back asserts against the server's.
   */
  traceId: string;
  /**
   * The parentless span. The trace takes its name and its whole metadata from
   * this one, so it is both a subject and the reason the other two name a
   * parent (see `OtelResourceSpanSeed.parentName`).
   */
  rootSpanName: string;
  /**
   * A child under the same resource and scope that sets nothing of its own.
   *
   * The control for the override below: it is what says the resource value
   * reaches a span that did not ask for it, so "the overriding span shows its
   * own value" cannot be satisfied by a build that stopped copying altogether.
   */
  siblingSpanName: string;
  /**
   * A child carrying `opik.metadata.service.name` of its own — the precedence
   * case.
   *
   * `withLeadingAttributes` prepends the resource copies to the span's own
   * attribute list so the span's own comes LATER and wins. That ordering is the
   * entire mechanism, and getting it backwards is the plausible-and-invisible
   * failure this exists for: a resource value silently overwriting what the
   * instrumentation itself measured, on every span of the service.
   */
  overridingSpanName: string;
  /** Exactly the metadata the root and the sibling must carry. */
  resourceMetadata: OtelResourceMetadata;
  /** Exactly the metadata the overriding span must carry. */
  overriddenMetadata: OtelResourceMetadata;
  /**
   * The key the override is on — `service.name`, which is also DOTTED.
   *
   * Named here rather than spelled at each call site because two specs turn on
   * it: the precedence assertion, and the quick filter whose whole subject is
   * that a key containing a dot can be filtered on at all.
   */
  overriddenKey: string;
  /**
   * A FLAT metadata key every span of the export carries, and the value it
   * carries — `integration`, which the service sets from the scope name.
   *
   * The control for the dotted-key filter spec: it is a key reached through the
   * identical chip, on the identical spans, differing from `service.name` in
   * nothing but the dot. Without it, an empty filtered table says only "the
   * filter matched nothing" and not "the dot is why".
   */
  flatMetadataKey: string;
  flatMetadataValue: string;
  /** The instrumentation scope the spans were sent under. */
  scope: { name: string; version: string };
  /** Every span name the export sends, in no particular order. */
  spanNames: string[];
}

export interface OtelResourceMetadataSpansFixtures {
  otelResourceMetadataSpans: OtelResourceMetadataSpansRef;
}

/**
 * One OTLP export whose RESOURCE and INSTRUMENTATION SCOPE are the subject
 * (OPIK-9427 / opik#9949): four resource attributes and a named, versioned
 * scope over a root span and two children, one of which overrides a resource
 * key with its own.
 *
 * Every resource attribute here is NAMESPACED and outside the `opik.` prefix,
 * which is the only shape `isCopiedResourceAttribute` copies. The attributes
 * that must NOT be copied are a separate claim with its own fixture
 * (`otelResourceExclusionSpans`) — keeping them out of this one is what lets
 * both spans' metadata be asserted WHOLE here, so a key that leaked in fails
 * as loudly as one that went missing.
 *
 * The fixture PROVES THE EXPORT LANDED before handing over: it polls until
 * every seeded span name is queryable and resolves the minted trace id from
 * them. A UI spec over an export that silently stored nothing would otherwise
 * wait for lines that were never going to appear, which is indistinguishable
 * from a rendering bug.
 *
 * Teardown deletes the minted trace, which cascades its spans. Spans do NOT
 * cascade from a project delete, and the run-prefix sweep in
 * `global-teardown.ts` does not know about them, so this delete is what
 * actually cleans up.
 */
export const test = baseTest.extend<OtelResourceMetadataSpansFixtures>({
  otelResourceMetadataSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const scope = {
      name: `${testNamespace}.instrumentation`,
      version: '4.9.27',
    };

    // The resource's own attributes, as a Collector sets them once per process.
    // `host.count` is an integer so the stored JSON type is observable; the
    // other three are the service/k8s conventions the PR's own tests use.
    const resourceAttributes = {
      'service.name': `${testNamespace}-resource-service`,
      'service.version': '2.4.4-resource',
      'host.count': 7,
      'k8s.pod.name': `${testNamespace}-pod`,
    } satisfies Record<string, string | number>;

    const overriddenKey = 'service.name';
    const overriddenServiceName = `${testNamespace}-span-own-service`;

    // `integration` is set by the service from the scope NAME, for every name
    // and not only ones it recognises — verified on this build. It is part of
    // the whole-metadata expectation for that reason, and it doubles as the
    // flat-key control the filter spec needs.
    const flatMetadataKey = 'integration';
    const resourceMetadata: OtelResourceMetadata = {
      ...resourceAttributes,
      'otel.scope.name': scope.name,
      'otel.scope.version': scope.version,
      [flatMetadataKey]: scope.name,
    };
    const overriddenMetadata: OtelResourceMetadata = {
      ...resourceMetadata,
      [overriddenKey]: overriddenServiceName,
    };

    const rootSpanName = `${testNamespace}-root`;
    const siblingSpanName = `${testNamespace}-sibling`;
    const overridingSpanName = `${testNamespace}-overrider`;
    const spanNames = [rootSpanName, siblingSpanName, overridingSpanName];

    const resources: OtelResourceSeed[] = [
      {
        attributes: resourceAttributes,
        scopes: [
          {
            name: scope.name,
            version: scope.version,
            spans: [
              { name: rootSpanName },
              { name: siblingSpanName, parentName: rootSpanName },
              {
                name: overridingSpanName,
                parentName: rootSpanName,
                // `opik.metadata.<key>` is how a span writes a metadata key of
                // its own, and the same prefix the resource copies are given —
                // so this collides with the copy on exactly the key under test.
                attributes: { [`opik.metadata.${overriddenKey}`]: overriddenServiceName },
              },
            ],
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
        `otelResourceMetadataSpans: the export was refused with ${status}: ${message}`,
      );
    }

    // Resolved from the stored spans, so the trace id is the server's answer
    // and not this fixture's copy of `convertOtelIdToUUIDv7`.
    const stored = await backendClient.waitForNamedSpans({
      projectId: project.id,
      names: spanNames,
    });
    const root = stored.find((span) => span.name === rootSpanName);
    if (root === undefined || root.traceId === '') {
      throw new Error(
        `otelResourceMetadataSpans: the root span '${rootSpanName}' stored no trace id, so the ` +
          'export minted no trace to assert on',
      );
    }
    const traceId = root.traceId;

    try {
      const ref: OtelResourceMetadataSpansRef = {
        traceId,
        rootSpanName,
        siblingSpanName,
        overridingSpanName,
        resourceMetadata,
        overriddenMetadata,
        overriddenKey,
        flatMetadataKey,
        flatMetadataValue: scope.name,
        scope,
        spanNames,
      };

      await testInfo.attach('opik.otelResourceMetadataSpans', {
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
            `[otelResourceMetadataSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './span-cost-merge-spans.fixture';
