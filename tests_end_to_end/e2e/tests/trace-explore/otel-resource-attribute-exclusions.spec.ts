import { test, expect } from '@e2e/fixtures';
import type { OtelExclusionSpanRef, OtelResourceExclusionSpansRef } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { BackendClient, TrackedSpanRef } from '@e2e/core/backend';

/**
 * The resource attributes opik#9949 must NOT copy, and the span processing they
 * must not change (OPIK-9427).
 *
 * This is the half of #9949 with the worst failure mode, and the reason is the
 * level rather than the key: a resource attribute is sent once for a whole
 * process, so a leak does not spoil one span — it retypes, re-prices or
 * re-threads EVERY span of that service, silently and plausibly. The export
 * still answers 200, the spans are still stored, the panel still renders, and
 * the facts are simply wrong.
 *
 * `isCopiedResourceAttribute` is what prevents it, with three rules, and the
 * fixture sends an attribute that exercises each:
 *
 *  - the key must contain a DOT, which excludes `thread_id`, `model`, `cipx`
 *    and `integration`;
 *  - it must be outside the `opik.` prefix, which excludes `opik.project_name`
 *    and — the one a reader is most likely to expect to be copied, since that
 *    prefix is how a SPAN writes metadata — `opik.metadata.team`;
 *  - it must not be on `RESOURCE_SKIPPED_METADATA_KEYS`, which is the only rule
 *    that catches `server.address`, `gen_ai.operation.name` and
 *    `opentelemetry.events`, all three being dotted and outside `opik.`.
 *
 * Every assertion below is a sharp either/or on a PROCESSED field rather than a
 * count, because the two most dangerous leaks are observable:
 * `gen_ai.operation.name=invoke_agent` retypes an LLM span `general`, and a
 * `server.address` ending in the Vertex marker flips a `gcp.gen_ai` span's
 * provider from `google_ai` to `google_vertexai` — a different price table, so
 * the cost attribution of every span of the service moves.
 *
 * Two things make the absences mean something rather than being satisfied by
 * empty metadata:
 *
 *  - a CONTROL attribute, `service.name`, is copied in the same export, so a
 *    build that stored no resource metadata at all fails here;
 *  - a DECOY span sends the same two dangerous attributes at SPAN level, where
 *    they are legitimate, and is asserted to have been retyped and re-provided
 *    by them. Without it, "no leak" is equally satisfied by a build that
 *    ignores these attributes everywhere, including where a user needs them —
 *    the spec would pass while the feature it guards had been deleted.
 */

/** Every span of the routed project, by name, with the population pinned first. */
async function readSeededSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: OtelResourceExclusionSpansRef,
): Promise<Map<string, TrackedSpanRef>> {
  const stored = await backendClient.listTrackedSpans({ projectId });
  expect(
    stored.map((span) => span.name).sort(),
    'the routed project holds exactly the three exported spans',
  ).toEqual([...seed.spanNames].sort());
  return new Map(stored.map((span) => [span.name, span]));
}

/** One seeded span, asserted present before it is returned. */
function spanNamed(spans: Map<string, TrackedSpanRef>, name: string): TrackedSpanRef {
  const span = spans.get(name);
  expect(span, `span '${name}' reached the backend`).toBeDefined();
  return span!;
}

/** Assert one span was stored and processed exactly as the fixture declares. */
function assertSpanMatches(stored: TrackedSpanRef, expected: OtelExclusionSpanRef): void {
  // Metadata WHOLE, which is what states the absences and the control in one
  // comparison: a copied key that should have been skipped fails as loudly as
  // the control key going missing, and neither can hide behind the other.
  expect(stored.metadata, `${expected.name}: whole metadata`).toEqual(expected.metadata);
  expect(stored.type, `${expected.name}: span type`).toBe(expected.type);
  expect(stored.model, `${expected.name}: resolved model`).toBe(expected.model);
  expect(stored.provider, `${expected.name}: resolved provider`).toBe(expected.provider);
}

test.describe(
  'OTel ingestion — resource attributes Opik acts on are not copied',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'No acted-on resource attribute reaches span metadata, and none changes how a span is processed',
      { tag: ['@cap:traces.otel-resource-attributes'] },
      async ({ otelResourceExclusionSpans: seed, backendClient }) => {
        // No page: the subject is what the ingestion endpoint made of a
        // resource block. The panel is the test below, over these same spans.
        const spans = await test.step('Read the exported spans back', async () =>
          readSeededSpans(backendClient, seed.routedProjectId, seed));

        const root = spanNamed(spans, seed.rootSpan.name);
        const llm = spanNamed(spans, seed.llmSpan.name);
        const decoy = spanNamed(spans, seed.decoySpan.name);

        await test.step('The control attribute WAS copied, so the absences below mean something', async () => {
          // First, because everything after it is an absence. An export whose
          // resource copy silently did nothing would satisfy eight absence
          // checks perfectly; this is what rules that out.
          for (const [name, span] of [
            [seed.rootSpan.name, root],
            [seed.llmSpan.name, llm],
            [seed.decoySpan.name, decoy],
          ] as const) {
            expect(span.metadata?.[seed.controlKey], `${name} carries the control key`).toBe(
              seed.controlValue,
            );
          }
        });

        await test.step('Each span was stored and processed exactly as expected', async () => {
          // The llm span is the sharp one: it carries the same `gen_ai.*`
          // attributes as the decoy and differs from it in nothing but WHERE
          // the two dangerous attributes were sent. So `llm`/`google_ai` here
          // beside `general`/`google_vertexai` there is the whole claim, and
          // the plain root is the case with no `gen_ai.*` at all.
          assertSpanMatches(root, seed.rootSpan);
          assertSpanMatches(llm, seed.llmSpan);
          assertSpanMatches(decoy, seed.decoySpan);
        });

        await test.step('The decoy proves the two assertions above can discriminate', async () => {
          // Stated as an inequality rather than left implicit in the two
          // `toBe`s. If the attributes were being ignored at every level, both
          // spans would read `llm`/`google_ai` and every assertion above would
          // still pass — the spec would be green over a build with the feature
          // removed. These two lines are what make that impossible.
          expect(
            decoy.type,
            'a span-level gen_ai.operation.name really does retype the span',
          ).not.toBe(llm.type);
          expect(
            decoy.provider,
            'a span-level server.address really does re-resolve the provider',
          ).not.toBe(llm.provider);
        });

        await test.step('No excluded VALUE survived under any other key', async () => {
          // By value, not by key. A copy that renamed a key on its way through
          // — stripping a prefix, lower-casing, re-namespacing — would leave
          // every by-key assertion green while the data still leaked. The decoy
          // is excluded from this sweep because it legitimately carries two of
          // these values, at span level, which is the point of it.
          const excludedValues = Object.values(seed.excludedAttributes);
          for (const [name, span] of [
            [seed.rootSpan.name, root],
            [seed.llmSpan.name, llm],
          ] as const) {
            const stored = Object.values(span.metadata ?? {}).map((value) => String(value));
            for (const leaked of excludedValues) {
              expect(stored, `${name} stores no leaked value '${leaked}'`).not.toContain(leaked);
            }
          }
        });

        await test.step("The trace reports the scope's integration, not the resource attribute of the same name", async () => {
          // `providers` is NOT part of the copy and not stored on the row:
          // `TraceDAO.getMetadataWithProviders` prepends it at READ time, as an
          // aggregate over the providers of the trace's own spans. It is
          // therefore eventually consistent with the span writes — polled to
          // settle so the exhaustive comparison below is not a race — and it is
          // asserted as a SET, since nothing fixes the array's order.
          const expectedProviders = [seed.llmSpan.provider, seed.decoySpan.provider].filter(
            (provider): provider is string => provider !== null,
          );
          await expect
            .poll(
              async () => {
                const providers = (await backendClient.getTraceMetadata(seed.traceId))?.metadata
                  ?.providers;
                return Array.isArray(providers) ? [...providers].sort() : null;
              },
              {
                message: "the trace's provider roll-up settles over both spans",
                timeout: 30_000,
                intervals: [500, 1_000, 2_000],
              },
            )
            .toEqual([...expectedProviders].sort());

          const trace = await backendClient.getTraceMetadata(seed.traceId);
          expect(trace, `GET /v1/private/traces/${seed.traceId} must answer`).not.toBeNull();
          // Whole, and exactly the root span's copied keys plus that one
          // read-time addition. The trace is built by copying the root span's
          // metadata verbatim, so this is the same exclusion claim read through
          // a second table — and `integration` is the one key where a resource
          // attribute and an Opik-derived value compete for the same name.
          // Stating `providers` here rather than deleting it from the
          // comparison keeps the assertion exhaustive: a leaked resource
          // attribute arriving on the trace still fails.
          expect(trace!.metadata, "the trace's whole metadata").toEqual({
            ...seed.rootSpan.metadata,
            providers: expect.arrayContaining(expectedProviders),
          });
          expect(
            Object.keys(trace!.metadata ?? {}).sort(),
            "the trace's keys are the root span's plus the roll-up",
          ).toEqual([...Object.keys(seed.rootSpan.metadata), 'providers'].sort());
          // The thread is the second effect of a `thread_id` leak and the one a
          // metadata read cannot see: the service reads `thread_id` out of the
          // root span's metadata to route the trace, so a leak would move every
          // trace of this service into a thread nobody named.
          expect(trace!.threadId, 'the leaked thread_id routed the trace nowhere').toBeNull();
        });

        await test.step('The resource opik.project_name still ROUTED the export', async () => {
          // `opik.project_name` is skipped as an `opik.*` key, and it must
          // still be read for routing — two independent facts about one
          // attribute. A build that stopped reading it altogether would satisfy
          // the metadata half perfectly, and the header project is where its
          // spans would have gone, so its absence is the assertion.
          expect(
            await backendClient.listProjectsWithPrefix(seed.headerProjectName),
            'the projectName header named a project that was never created',
          ).toEqual([]);
        });
      },
    );

    test(
      "The trace panel's Metadata block renders the control key and no line for an excluded one",
      { tag: ['@cap:traces.details-tab'] },
      async ({ otelResourceExclusionSpans: seed, backendClient, page }) => {
        const spans = await test.step('The export really stored what the panel is about to be read for', async () => {
          // Settled at the API first: a UI assertion that an element is ABSENT
          // passes trivially over a seed that stored nothing, which is the one
          // failure mode an absence test cannot see for itself.
          const read = await readSeededSpans(backendClient, seed.routedProjectId, seed);
          assertSpanMatches(spanNamed(read, seed.llmSpan.name), seed.llmSpan);
          return read;
        });

        const logs = new LogsPage(page);
        const panel = await test.step('Open the exported trace and select the LLM span', async () => {
          await logs.goto(seed.routedProjectId);
          await logs.waitForReady();
          const opened = await logs.openTraceById(seed.traceId);
          await opened.waitForFullyLoaded();
          // The children only: the trace takes its name from its root span, so
          // the root's name legitimately resolves to two tree nodes.
          await opened.waitForSpanTreeNodes([seed.llmSpan.name, seed.decoySpan.name]);
          await opened.selectSpan(seed.llmSpan.name);
          await expect
            .poll(() => new URL(page.url()).searchParams.get('span'), {
              message: `the panel must be showing '${seed.llmSpan.name}' itself`,
            })
            .toBe(spanNamed(spans, seed.llmSpan.name).id);
          await opened.openDetailsTab();
          return opened;
        });

        await test.step('The control line is rendered', async () => {
          // The positive half, and the precondition for every absence below: it
          // is what says the block drew the span's metadata at all rather than
          // being empty, collapsed or still loading.
          await expect(
            panel.attributeLine('Metadata', seed.controlKey),
            `the ${seed.controlKey} line`,
          ).toHaveCount(1);
          await expect(
            panel.attributeLine('Metadata', seed.controlKey),
            'and it carries the resource value',
          ).toContainText(seed.controlValue);
        });

        await test.step('No excluded resource attribute has a line of its own', async () => {
          // Every key the resource sent and the copy refused, one assertion
          // each so a single leak names itself. `integration` is deliberately
          // not in this list: it IS rendered, carrying the scope's value rather
          // than the resource's, which the API test pins.
          for (const key of Object.keys(seed.excludedAttributes)) {
            if (key === 'integration') continue;
            await expect(
              panel.attributeLine('Metadata', key),
              `no Metadata line for the excluded '${key}'`,
            ).toHaveCount(0);
          }
        });

        await test.step('The whole block is exactly the keys that were meant to survive', async () => {
          // Exhaustive, so a key nobody sent and nobody predicted also fails.
          // The per-key assertions above are what make a failure legible; this
          // is what makes the list complete.
          expect((await panel.codeBlockLines('Metadata')).sort()).toEqual(
            Object.entries(seed.llmSpan.metadata)
              .map(([key, value]) => `${key}: ${value}`)
              .sort(),
          );
        });
      },
    );
  },
);
