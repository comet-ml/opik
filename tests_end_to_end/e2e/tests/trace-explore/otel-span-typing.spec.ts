import { test, expect, OPERATION_NAME_ATTR, OPIK_SPAN_TYPE_ATTR } from '@e2e/fixtures';
import type { OtelSpanTypeSpansRef } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { BackendClient, BackendFilter, SpanPayload } from '@e2e/core/backend';

/**
 * What an OTLP export's `gen_ai.operation.name` and `opik.span_type` decide a
 * span's TYPE to be, and what the type then decides on screen (OPIK-9428,
 * opik#9981).
 *
 * The release gave OTLP ingestion a typing chain: a mapping rule may claim a
 * type as the attributes are walked, a well-known `gen_ai.operation.name`
 * overrides it, and an `opik.span_type` the enum recognises overrides that.
 * Nothing in the estate asserted a span type off OTLP attributes at all —
 * `claude-code-otel-cache-write-rate.spec.ts` asserts `llm` for a Claude Code
 * span and that is the whole of it.
 *
 * Retyping is the kind of change that is invisible where it happens and visible
 * everywhere else. The type drives the coloured badge in the trace tree and the
 * Logs Spans table, the `type` filter both of them read, and
 * `canOpenSpanInPlayground`. An `invoke_agent` span that used to store `llm`
 * and now stores `general` drops out of an LLM-type filter and loses its
 * Open-in-Playground door, with nothing on the page to say why.
 *
 * ## Why ten vectors, and why each carries so little
 *
 * Each one reaches exactly the step it is about. A stray `gen_ai.request.model`
 * would type half of them `llm` before an operation name was ever read, and the
 * set would stop discriminating between the steps — so the vectors carry the
 * fewest attributes that get them there, and two of them differ in a single
 * attribute from the vector beside them (see the fixture).
 *
 * ## Why a browser for the last two
 *
 * Because `span.type` being right is not the claim a user would make. The
 * decisive pair is two spans with BYTE-IDENTICAL input differing only in
 * operation name: the `llm` one is offered Open in Playground and the `general`
 * one is not. An API-only assertion on the stored type would pass while saying
 * nothing about the door, and `canOpenSpanInPlayground` gates on the input
 * parsing as messages as well as on the type — which is why the pair shares its
 * payload rather than merely having one each.
 *
 * Deterministic and free: attributes only, no model call, no clock.
 */

/** The category filter the Spans table and the trace tree both build for a type. */
function typeFilter(type: string): BackendFilter[] {
  return [{ field: 'type', type: 'category', operator: '=', value: type }];
}

/**
 * Every span in the project by name, once all twelve are queryable.
 *
 * Project-wide rather than per trace, because the filter assertions below are
 * closed sets over the project: a type filter is answered by the project's whole
 * span population, so a vector the fixture failed to seed has to fail here
 * rather than quietly shrink an expected set to match the actual one.
 */
async function readSeededSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: OtelSpanTypeSpansRef,
): Promise<Map<string, string>> {
  const expectedCount = seed.vectors.length + seed.pair.length;

  await expect
    .poll(async () => (await backendClient.listSpanRefs({ projectId })).length, {
      timeout: 60_000,
      intervals: [500, 1_000, 2_000],
    })
    .toBe(expectedCount);

  const spans = await backendClient.listSpanRefs({ projectId });
  expect(spans, 'the project carries exactly the seeded spans').toHaveLength(expectedCount);
  const byName = new Map(spans.map((s) => [s.name, s.id]));
  expect(byName.size, 'every seeded span has its own name').toBe(expectedCount);
  return byName;
}

/** The id of the span seeded under `name`, asserted to have landed. */
function idOf(byName: Map<string, string>, name: string): string {
  const id = byName.get(name);
  expect(id, `span ${name} was seeded`).toBeDefined();
  return id!;
}

test.describe(
  'OTel ingestion — span typing from the operation name and opik.span_type',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'each vector stores the type its own rule decides, and the type filter returns exactly those spans',
      { tag: ['@cap:traces.otel-span-typing'] },
      async ({ otelSpanTypeSpans, project, backendClient }) => {
        const byName = await test.step('Read the seeded spans back once all of them are queryable', async () =>
          readSeededSpans(backendClient, project.id, otelSpanTypeSpans));

        // Read once per span, and re-read by nobody. Each payload is asserted
        // from several angles below, and fetching it per angle turns a ten-span
        // seed into thirty reads against a per-workspace rate limit — a burst
        // this spec has no reason to make.
        const payloads = await test.step('Read each vector’s stored payload', async () => {
          const read = new Map<string, SpanPayload>();
          for (const vector of otelSpanTypeSpans.vectors) {
            const payload = await backendClient.getSpanPayload(idOf(byName, vector.name));
            expect(payload, `${vector.key} is readable by id`).not.toBeNull();
            read.set(vector.key, payload!);
          }
          return read;
        });

        await test.step('Every vector stored the type its rule decides', async () => {
          for (const vector of otelSpanTypeSpans.vectors) {
            expect(payloads.get(vector.key)!.type, `${vector.key}: ${vector.rule}`).toBe(
              vector.expectedType,
            );
          }
        });

        await test.step('opik.span_type is consumed, not stored, and the operation name is kept as metadata', async () => {
          for (const vector of otelSpanTypeSpans.vectors) {
            const payload = payloads.get(vector.key)!;

            // `opik.span_type` is an instruction to Opik, not data the user
            // logged, and its rule drops it. A build that let it fall through
            // to the default bucket would publish it in the span's INPUT,
            // where it would show up in the Messages tab and in every input
            // search — which is why both buckets are named here rather than
            // only the one the rule mentions.
            const sentSpanType = OPIK_SPAN_TYPE_ATTR in vector.attributes;
            if (sentSpanType) {
              expect(
                JSON.stringify(payload.input ?? {}),
                `${vector.key}: ${OPIK_SPAN_TYPE_ATTR} must not reach the span's input`,
              ).not.toContain(OPIK_SPAN_TYPE_ATTR);
              expect(
                JSON.stringify(payload.metadata ?? {}),
                `${vector.key}: ${OPIK_SPAN_TYPE_ATTR} must not reach the span's metadata either`,
              ).not.toContain(OPIK_SPAN_TYPE_ATTR);
            }

            // The operation name, by contrast, IS the user's own data and its
            // rule records it. Asserted as the stored value, not merely as a
            // present key: this is the attribute a reader of the span uses to
            // understand why it is typed as it is, and a build that recorded
            // the key with the wrong value would be worse than one that
            // dropped it.
            const sentOperation = vector.attributes[OPERATION_NAME_ATTR];
            if (sentOperation !== undefined) {
              expect(
                payload.metadata,
                `${vector.key} must record the operation name it was typed from`,
              ).toMatchObject({ [OPERATION_NAME_ATTR]: sentOperation });
            }
          }
        });

        await test.step('The type filter answers each type with exactly the spans of that type', async () => {
          // The consequence of the typing, server-side: this is the read behind
          // the Spans table's own type chip and behind the trace tree's filter,
          // so a span that was retyped silently appears or disappears here.
          //
          // Expected sets derived from the vectors rather than listed, so the
          // fixture stays the single statement of what each span's type is —
          // and asserted as a SET EQUALITY including the pair's two spans, not
          // as "my spans are in there". A filter that also returned rows it
          // should have excluded is the usual shape of this bug, and a
          // containment check passes over it.
          const expectedByType = new Map<string, string[]>();
          for (const vector of otelSpanTypeSpans.vectors) {
            expectedByType.set(vector.expectedType, [
              ...(expectedByType.get(vector.expectedType) ?? []),
              idOf(byName, vector.name),
            ]);
          }
          for (const half of otelSpanTypeSpans.pair) {
            expectedByType.set(half.expectedType, [
              ...(expectedByType.get(half.expectedType) ?? []),
              idOf(byName, half.name),
            ]);
          }

          // Every type the enum defines is queried, including any the seed
          // produced none of: "guardrail returns one span" and "the filter is
          // ignored and returns everything" are told apart by the sets, but a
          // type nobody seeded is what catches a filter that fell back to
          // returning the lot.
          const allTypes = ['llm', 'tool', 'general', 'guardrail'];
          let covered = 0;
          for (const type of allTypes) {
            const expected = (expectedByType.get(type) ?? []).sort();
            covered += expected.length;
            const answered = (
              await backendClient.listSpanIds({ projectId: project.id, filters: typeFilter(type) })
            ).sort();
            expect(
              answered,
              `the '${type}' filter must answer exactly the ${expected.length} span(s) of that type`,
            ).toEqual(expected);
          }

          // The partition itself: every seeded span is accounted for by exactly
          // one type, so a vector whose type was wrong in a way that happened
          // to be self-consistent above still fails here.
          expect(
            covered,
            'the four type filters between them must account for every seeded span, once each',
          ).toBe(otelSpanTypeSpans.vectors.length + otelSpanTypeSpans.pair.length);
        });
      },
    );

    test(
      'two spans with the same input differ only in type, and only the llm one is offered the Playground',
      { tag: ['@cap:traces.otel-span-typing'] },
      async ({ otelSpanTypeSpans, project, backendClient, page }) => {
        const byName = await test.step('Read the seeded spans back once all of them are queryable', async () =>
          readSeededSpans(backendClient, project.id, otelSpanTypeSpans));

        await test.step('The pair really differs in type and in nothing else', async () => {
          // The fixture's premises, proved through the API before the browser
          // is opened. Without this the UI assertions below could both be
          // satisfied by a pair that differed in its PAYLOAD — one input the
          // message detector claims and one it does not — which is a different
          // explanation for the button appearing on one and not the other, and
          // the one this spec is specifically not about.
          const payloads = new Map<string, { type: string | null; input: string }>();
          for (const half of otelSpanTypeSpans.pair) {
            const payload = await backendClient.getSpanPayload(idOf(byName, half.name));
            expect(payload, `${half.key} is readable by id`).not.toBeNull();
            expect(payload!.type, `${half.key} is typed from its operation name`).toBe(
              half.expectedType,
            );
            payloads.set(half.key, {
              type: payload!.type,
              input: JSON.stringify(payload!.input),
            });
          }

          const [first, second] = otelSpanTypeSpans.pair;
          expect(
            payloads.get(first.key)!.input,
            'both halves must have stored the identical input — the type is the only difference',
          ).toBe(payloads.get(second.key)!.input);
          expect(
            payloads.get(first.key)!.type,
            'and they must genuinely differ in type, or the comparison below is vacuous',
          ).not.toBe(payloads.get(second.key)!.type);
          // The payload has to be the shape the Playground can load, or the
          // button would be absent on BOTH halves and the test could not fail.
          expect(
            payloads.get(first.key)!.input,
            'the seeded input is a messages payload, which is what makes the door reachable at all',
          ).toContain('"messages"');
        });

        const logs = new LogsPage(page);

        const panel = await test.step('Open the pair’s trace in the Logs panel', async () => {
          await logs.goto(project.id);
          const opened = await logs.openTraceById(otelSpanTypeSpans.pairTraceId);
          await opened.waitForFullyLoaded();
          return opened;
        });

        await test.step('The span tree holds both halves of the pair before either is selected', async () => {
          // Gating on the count rather than on the node rules out a tree that
          // holds only one of the two, which would make the absence assertion
          // below pass for the wrong reason. See `waitForSpanTree` for why this
          // needs more than a locator wait.
          await panel.waitForSpanTree(otelSpanTypeSpans.pair.length);
        });

        for (const half of otelSpanTypeSpans.pair) {
          await test.step(`The ${half.expectedType} span ${half.offersPlayground ? 'offers' : 'does not offer'} Open in Playground`, async () => {
            await panel.selectSpan(half.name);
            // Pin the assertion to the span that is actually selected:
            // `selectSpan` only waits for SOME span to be in the URL, and the
            // absence assertion below would be satisfied outright by a click
            // that left the viewer on the trace or on the other span.
            await expect
              .poll(() => new URL(page.url()).searchParams.get('span'), {
                message: `the panel must be showing '${half.name}' itself`,
              })
              .toBe(idOf(byName, half.name));

            if (half.offersPlayground) {
              await expect(
                panel.openInPlaygroundButton,
                'an llm span whose input is messages can be loaded into the Playground',
              ).toBeVisible();
            } else {
              // The door that closes on upgrade. Count, not visibility: the
              // toolbar does not render the button at all for a span the
              // predicate declines, and `toBeHidden` would also pass for a
              // button that was merely off-screen.
              await expect(
                panel.openInPlaygroundButton,
                `a ${half.expectedType} span offers no Playground door, however LLM-shaped its input`,
              ).toHaveCount(0);
            }
          });
        }
      },
    );
  },
);
