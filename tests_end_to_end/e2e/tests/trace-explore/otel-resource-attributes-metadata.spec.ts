import { test, expect } from '@e2e/fixtures';
import type { OtelResourceMetadata, OtelResourceMetadataSpansRef } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { BackendClient, TrackedSpanRef } from '@e2e/core/backend';

/**
 * OTLP resource attributes and the instrumentation scope kept in span metadata,
 * and handed up to the trace the root span minted (OPIK-9427 / opik#9949).
 *
 * Before #9949 a Collector's `resource` block was read for routing and for the
 * environment and then thrown away, so every service-wide fact an OTLP sender
 * sets once — `service.name`, `service.version`, the k8s pod, the
 * instrumentation library and its version — was simply absent from the span a
 * user opens. The change copies each namespaced resource attribute onto every
 * span of its scopeSpans block as `opik.metadata.<key>`, adds the scope as
 * `otel.scope.name` / `otel.scope.version`, and prepends them to the span's own
 * attribute list (`withLeadingAttributes`) so that a span writing the same
 * metadata key comes LATER and wins.
 *
 * Two things here are worth a permanent spec, and neither is "the keys appear".
 *
 * The first is the PRECEDENCE, which is the half that fails silently. A
 * resource value overwriting what the instrumentation itself measured is
 * plausible, wrong, and invisible: the key is present, the value is
 * well-formed, and it is wrong on every span of the service at once. Getting
 * `withLeadingAttributes` backwards is a one-line change with exactly that
 * effect, and the sibling span under the same resource is what makes the
 * assertion discriminate — without it, "the overriding span shows its own
 * value" is equally satisfied by a build that stopped copying altogether.
 *
 * The second is the JSON TYPE. `host.count` is exported as an OTLP `intValue`
 * and must be stored as the integer `7`; the copy preserves the `AnyValue` it
 * was handed, so a copy that round-tripped through text would store `"7"` and
 * every by-key assertion would still pass. The panel renders both identically,
 * which is why that one is asserted at the API.
 *
 * The estate reaches none of this today. `otel-project-name-routing.spec.ts` is
 * the only spec that touches OTLP-ingested metadata at the resource level and
 * it asserts the opposite half — that `opik.project_name` is DROPPED — so it
 * stays green if the copy never happens at all.
 */

/**
 * One metadata map as the panel's default YAML mode renders it: one
 * `key: value` line per entry.
 *
 * Compared as a SORTED set rather than in order. The order the panel draws is
 * the key order of the JSON the server serialised, which is ClickHouse's
 * answer and not this spec's to claim — but "these lines and no others" is
 * still the assertion worth making, and sorting both sides keeps it exhaustive
 * without pinning something no requirement fixes. A missing key, an extra key
 * and a wrong value all still fail.
 */
function metadataLines(metadata: OtelResourceMetadata): string[] {
  return Object.entries(metadata)
    .map(([key, value]) => `${key}: ${value}`)
    .sort();
}

/**
 * Every span of the project, by name, once the whole seeded population is
 * queryable and nothing else is.
 *
 * The population is pinned before anything is looked up. A read that also
 * returned a span from elsewhere in the project would still find all three
 * seeded ones and satisfy every lookup below, and the precedence claim is only
 * meaningful if the sibling being compared is the sibling that was seeded.
 */
async function readSeededSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: OtelResourceMetadataSpansRef,
): Promise<Map<string, TrackedSpanRef>> {
  const stored = await backendClient.listTrackedSpans({ projectId });
  expect(
    stored.map((span) => span.name).sort(),
    'the project holds exactly the three exported spans',
  ).toEqual([...seed.spanNames].sort());
  return new Map(stored.map((span) => [span.name, span]));
}

/** One seeded span, asserted present before it is returned. */
function spanNamed(spans: Map<string, TrackedSpanRef>, name: string): TrackedSpanRef {
  const span = spans.get(name);
  expect(span, `span '${name}' reached the backend`).toBeDefined();
  return span!;
}

test.describe(
  'OTel ingestion — resource attributes and the instrumentation scope in metadata',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      "Every span under a resource carries its attributes and scope, the root hands them to its trace, and a span's own value wins",
      { tag: ['@cap:traces.otel-resource-attributes'] },
      async ({ otelResourceMetadataSpans: seed, project, backendClient }) => {
        // No page. The subject is what the ingestion endpoint stored, and the
        // panel renders whatever came out of it — so reading this through a
        // browser would add a rendering failure mode to an assertion about a
        // mapping. The panel is the test below, over these same spans.
        const spans = await test.step('Read the exported spans back', async () =>
          readSeededSpans(backendClient, project.id, seed));

        const root = spanNamed(spans, seed.rootSpanName);
        const sibling = spanNamed(spans, seed.siblingSpanName);
        const overrider = spanNamed(spans, seed.overridingSpanName);

        await test.step('The export really arrived as one tree, so the root is the root', async () => {
          // The trace's metadata is the metadata of the span with NO parent,
          // and the service picks the FIRST such span it encounters when
          // several share a trace id. If the parent links had not landed, all
          // three spans would be roots and which one the trace copied would be
          // a race — so this is what makes the trace assertion below a claim
          // about the copy rather than about scheduling.
          expect(root.parentSpanId, 'the root span has no parent').toBeNull();
          expect(sibling.parentSpanId, 'the sibling hangs off the root').toBe(root.id);
          expect(overrider.parentSpanId, 'the overriding span hangs off the root').toBe(root.id);
          expect(
            new Set([root.traceId, sibling.traceId, overrider.traceId]),
            'all three spans are on the one trace the export minted',
          ).toEqual(new Set([seed.traceId]));
        });

        await test.step('The root and the sibling carry exactly the resource and scope keys', async () => {
          // Whole, not by key. The copy is a loop over the resource's
          // attributes, so the failure that matters is a key set that is wrong
          // at the edges — one attribute silently dropped by a filter, or one
          // the filter should have caught leaking in. Only a whole comparison
          // sees both, and it also pins `integration`, which the service sets
          // from the scope name for every name and not just recognised ones.
          expect(root.metadata, "the root span's whole metadata").toEqual(seed.resourceMetadata);
          expect(sibling.metadata, "the sibling's whole metadata").toEqual(seed.resourceMetadata);
        });

        await test.step('The integer resource attribute kept its JSON type', async () => {
          // `toEqual` above already distinguishes 7 from "7". This states it
          // separately because it is the claim a reader would otherwise have to
          // infer from the fixture: the copy hands the original `AnyValue`
          // through untouched, and a copy that serialised via text would store
          // every number as a string while passing every by-key assertion. The
          // panel renders the two identically, so the API is the only place it
          // is observable at all.
          expect(typeof root.metadata?.['host.count'], 'host.count is a JSON number').toBe(
            'number',
          );
        });

        await test.step("The overriding span shows its OWN value and keeps the resource's others", async () => {
          // The precedence half, and the reason the sibling exists. Both spans
          // sit under the same resource and the same scope; they differ in one
          // attribute, which one of them sets for itself. So this comparison
          // fails in both directions that matter — a resource value that beat
          // the span's own, and a span that lost the resource's other keys
          // because its own attribute list replaced them instead of extending
          // them.
          expect(overrider.metadata, "the overriding span's whole metadata").toEqual(
            seed.overriddenMetadata,
          );
          expect(
            overrider.metadata?.[seed.overriddenKey],
            'the span-level value wins on the contested key',
          ).not.toBe(seed.resourceMetadata[seed.overriddenKey]);
        });

        await test.step('The trace the root span minted carries the same keys', async () => {
          const trace = await backendClient.getTraceMetadata(seed.traceId);
          expect(trace, `GET /v1/private/traces/${seed.traceId} must answer`).not.toBeNull();
          // Whole again. The trace is built by copying the root span's metadata
          // verbatim, so the two must agree exactly — and this is the read a
          // user gets on the Traces table, which is a different row in a
          // different table from the span.
          //
          // Exactly equal, with no allowance for the `providers` roll-up
          // `TraceDAO.getMetadataWithProviders` prepends at read time: no span
          // of this export carries a provider, so there is nothing to roll up
          // and the key is absent. The exclusions spec drives the case where it
          // is not, and states it.
          expect(trace!.metadata, "the trace's whole metadata").toEqual(seed.resourceMetadata);
          expect(trace!.name, 'the trace took the root span of the export').toBe(
            seed.rootSpanName,
          );
          // Not threaded. The service reads `thread_id` out of the root span's
          // metadata to route a trace into a thread, and none of the copied
          // keys is spelled that way — so an empty thread here is the observable
          // half of the resource copy not having invented one. The exclusion
          // spec drives the case where the resource tries.
          expect(trace!.threadId, 'the copy routed the trace into no thread').toBeNull();
        });
      },
    );

    test(
      "The trace panel's Metadata block renders every copied key, and each span's own value",
      { tag: ['@cap:traces.details-tab'] },
      async ({ otelResourceMetadataSpans: seed, project, backendClient, page }) => {
        const spans = await test.step('The export really stored what the panel is about to be read for', async () => {
          // A UI assertion over a seed that silently failed is a test that
          // cannot fail: the lines below would never appear, and the wait for
          // them would be indistinguishable from a rendering bug. So the
          // storage claim is settled at the API first, and only then is the
          // browser opened — what is asserted here is that the Details tab
          // RENDERS what the API says is there.
          const read = await readSeededSpans(backendClient, project.id, seed);
          expect(spanNamed(read, seed.rootSpanName).metadata).toEqual(seed.resourceMetadata);
          expect(spanNamed(read, seed.overridingSpanName).metadata).toEqual(
            seed.overriddenMetadata,
          );
          return read;
        });

        const logs = new LogsPage(page);
        const panel = await test.step('Open the exported trace', async () => {
          await logs.goto(project.id);
          await logs.waitForReady();
          const opened = await logs.openTraceById(seed.traceId);
          await opened.waitForFullyLoaded();
          // The two CHILDREN, not `seed.spanNames`. The trace takes its name
          // from its root span, so the tree legitimately renders two nodes
          // labelled with the root's name — the trace and the span — and
          // `waitForSpanTreeNodes` asserts each name resolves exactly once.
          // The children are the nodes this test selects, and the root's own
          // rendering is the trace-level block asserted below.
          await opened.waitForSpanTreeNodes([seed.siblingSpanName, seed.overridingSpanName]);
          await opened.openDetailsTab();
          return opened;
        });

        await test.step("The trace's own Metadata block holds one line per copied key and no others", async () => {
          // The trace, with no span selected — the first thing a user sees. The
          // whole line list rather than a lookup for one key: a marker lookup
          // passes for a block that also rendered keys nobody sent, which is
          // what a leaking copy looks like from the outside.
          expect((await panel.codeBlockLines('Metadata')).sort()).toEqual(
            metadataLines(seed.resourceMetadata),
          );
        });

        await test.step('The sibling span renders the resource value', async () => {
          await panel.selectSpan(seed.siblingSpanName);
          // Pin the assertions to the span actually selected. `selectSpan` only
          // waits for SOME span to be in the URL, and the root beside this one
          // renders the identical metadata — so a click that landed on it would
          // satisfy every line below and give a test that cannot fail.
          await expect
            .poll(() => new URL(page.url()).searchParams.get('span'), {
              message: `the panel must be showing '${seed.siblingSpanName}' itself`,
            })
            .toBe(spanNamed(spans, seed.siblingSpanName).id);
          await panel.openDetailsTab();
          expect((await panel.codeBlockLines('Metadata')).sort()).toEqual(
            metadataLines(seed.resourceMetadata),
          );
        });

        await test.step('The overriding span renders its own value on the same key', async () => {
          await panel.selectSpan(seed.overridingSpanName);
          await expect
            .poll(() => new URL(page.url()).searchParams.get('span'), {
              message: `the panel must be showing '${seed.overridingSpanName}' itself`,
            })
            .toBe(spanNamed(spans, seed.overridingSpanName).id);
          await panel.openDetailsTab();
          // The two blocks differ in exactly one line, which is the point: the
          // panel is reading per span and not caching the trace's copy. The
          // sibling's value is asserted absent as well, because a block that
          // rendered BOTH values for the key — a merge rather than an
          // override — would otherwise satisfy a lookup for the right one.
          expect((await panel.codeBlockLines('Metadata')).sort()).toEqual(
            metadataLines(seed.overriddenMetadata),
          );
          await expect(
            panel.attributeLine('Metadata', seed.overriddenKey),
            'exactly one line for the contested key',
          ).toHaveCount(1);
          await expect(
            panel.attributeLine('Metadata', seed.overriddenKey),
            "and it carries the span's own value",
          ).toContainText(String(seed.overriddenMetadata[seed.overriddenKey]));
        });
      },
    );

    test(
      'Two instrumentation scopes in one export each get their own otel.scope.name, while integration stays batch-wide',
      { tag: ['@cap:traces.otel-resource-attributes'] },
      async ({ otelResourceScopeSpans: seed, project, backendClient }) => {
        // API-only, deliberately. The claim is which value was stored under
        // which key for which span; the rendering of a metadata line is
        // asserted by the test above over the same block, and an API-level spec
        // that tagged a UI capability would make a tab nobody drove here read
        // as covered.
        const spans = await test.step('Read both scopes\' spans back', async () => {
          const stored = await backendClient.listTrackedSpans({ projectId: project.id });
          expect(
            stored.map((span) => span.name).sort(),
            'the project holds exactly the two exported spans',
          ).toEqual([...seed.spanNames].sort());
          return new Map(stored.map((span) => [span.name, span]));
        });

        const first = spanNamed(spans, seed.firstScope.spanName);
        const second = spanNamed(spans, seed.secondScope.spanName);

        await test.step('Each span carries its OWN scope name and version', async () => {
          // Per scope, because `toMetadataAttributes` is called once per
          // scopeSpans block. A single-scope export cannot tell a per-scope
          // value from a batch-wide one at all, which is why this shape is the
          // only one that catches `otel.scope.*` regressing to batch-wide.
          // Both fields, because a build that wrote one scope's name to both
          // spans while versioning them correctly is still broken.
          expect(first.metadata?.['otel.scope.name']).toBe(seed.firstScope.name);
          expect(first.metadata?.['otel.scope.version']).toBe(seed.firstScope.version);
          expect(second.metadata?.['otel.scope.name']).toBe(seed.secondScope.name);
          expect(second.metadata?.['otel.scope.version']).toBe(seed.secondScope.version);
        });

        await test.step('Both carry the shared resource attribute, being under one resource', async () => {
          // The control for the assertion above: the two spans differ in their
          // scope and agree on their resource, so a build that had muddled the
          // two levels fails here rather than passing both halves.
          expect(first.metadata?.[seed.resourceKey]).toBe(seed.resourceValue);
          expect(second.metadata?.[seed.resourceKey]).toBe(seed.resourceValue);
        });

        await test.step('Both report integration as the FIRST scope, so the second span disagrees with itself', async () => {
          // Pre-existing behaviour, pinned here because #9949 is what puts a
          // contradicting value next to it: `integration` is resolved once for
          // the whole batch from the first scope, so the second scope's span
          // shows its own `otel.scope.name` and the OTHER scope's name as
          // `integration` on adjacent lines of one Metadata block. Asserted
          // rather than left implicit so that a build which made `integration`
          // per-scope — a reasonable-looking fix — is a visible, deliberate
          // change here instead of a silent one.
          expect(first.metadata?.integration).toBe(seed.firstScope.name);
          expect(second.metadata?.integration).toBe(seed.firstScope.name);
          expect(
            second.metadata?.integration,
            "the second scope's span really does disagree with its own scope name",
          ).not.toBe(second.metadata?.['otel.scope.name']);
        });
      },
    );
  },
);
