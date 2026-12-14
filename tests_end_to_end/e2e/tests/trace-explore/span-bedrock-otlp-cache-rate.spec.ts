import {
  test,
  expect,
  BEDROCK_CACHE_MODEL,
  BEDROCK_CACHE_PROVIDER,
  BEDROCK_CACHE_SAVING,
  BEDROCK_OTEL_GENAI_KEY,
  BEDROCK_NO_CACHE_KEY,
} from '@e2e/fixtures';
import type { BedrockOtlpCacheSpansRef } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import { displayedCost } from '@e2e/core/money';
import type { BackendClient, SpanCostRef } from '@e2e/core/backend';

/**
 * A Bedrock span's cached tokens, arriving through OTLP, bill at the cache rate
 * ONCE (OPIK-9428, opik#9981).
 *
 * The release added an `otel_genai` input variant to
 * `BedrockConverseUsageFormat` — the arm that reads an OTel GenAI
 * instrumentation's dotted `cache_read.input_tokens` /
 * `cache_creation.input_tokens` on a Bedrock-served model, where the reported
 * input COUNTS THE CACHE INSIDE IT. Every other Bedrock spelling reports the
 * input with the cache beside it, so the two conventions have to be told apart
 * from the numbers, and getting it wrong bills the same tokens at two rates.
 *
 * Nothing in the estate reached this. `span-cache-dialect-parity.spec.ts` has
 * the only OTLP cost vector there is, and it runs on **Anthropic** — a provider
 * whose format already handled this shape. `span-native-usage-shape-cost.spec.ts`
 * holds the Bedrock Converse camelCase vector, but as a REST write, which skips
 * ingestion's mapping entirely.
 *
 * ## Why the twin, and why the two controls
 *
 * The cached vector alone proves almost nothing. $0.054 is one number, and a
 * spec that only asserted it would pass against a build that read the cache
 * counts into the fresh-input bucket as long as the table happened to agree —
 * so the **no-cache twin** is what makes this a test of which bucket each count
 * landed in. Same gross input, same output, no cache keys: $0.066. The $0.012
 * between them is exactly the two cache buckets leaving the $3/M input rate,
 * and it is asserted as a difference in its own right.
 *
 * The two controls answer the other half. `otel_genai` is checked FIRST in the
 * variant list and matches on a name `converse` shares, so the new arm can also
 * capture spans the old one used to serve. The camelCase and undotted
 * snake_case spellings are those spans, and they must still come out at
 * $0.054 — which is what separates "the new variant priced the new case right"
 * from "the new variant stole the old one's".
 *
 * ## Surfaces
 *
 * Both. The arithmetic is the API's and is asserted there, including the stored
 * usage map first — a key the write path renamed prices exactly like a key the
 * reader never looked at. The browser half then reads the two amounts that
 * genuinely differ on screen: unlike the cache-dialect spec, where all eight
 * vectors sat under `formatCost`'s $0.01 floor and rendered the identical
 * `<$0.01`, these land on **$0.05** and **$0.06** — a discriminating pair, which
 * is the only kind worth opening a browser for.
 *
 * Deterministic and free: token counts against a shipped price row, no model
 * call, no clock, nothing seeded through the UI.
 */

/**
 * Every seeded span by name, once all of them are queryable.
 *
 * The count is asserted rather than only the lookup, for the reason the
 * cache-dialect spec gives: a read that also returned another trace's spans
 * would still find every seeded one and pass. It is also where an export the
 * backend answered 200 for and then dropped shows up — as a short read here,
 * rather than as a missing cost further down.
 */
async function readSeededSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: BedrockOtlpCacheSpansRef,
): Promise<Map<string, SpanCostRef>> {
  await expect
    .poll(
      async () =>
        (await backendClient.listSpanCosts({ projectId, traceId: seed.traceId })).length,
      { timeout: 60_000, intervals: [500, 1_000, 2_000] },
    )
    .toBe(seed.spans.length);

  const spans = await backendClient.listSpanCosts({ projectId, traceId: seed.traceId });
  expect(spans, 'the trace carries exactly the seeded spans').toHaveLength(seed.spans.length);
  return new Map(spans.map((s) => [s.name, s]));
}

/**
 * The span seeded under `key`, asserted to have landed before it is used.
 *
 * A vector the fixture failed to seed would otherwise surface as an `undefined`
 * every assertion below had to code around, which is the shape that turns a
 * broken seed into a green run.
 */
function spanFor(
  byName: Map<string, SpanCostRef>,
  seed: BedrockOtlpCacheSpansRef,
  key: string,
): SpanCostRef {
  const vector = seed.spans.find((s) => s.key === key);
  expect(vector, `the fixture must seed a '${key}' vector`).toBeDefined();
  const span = byName.get(vector!.name);
  expect(span, `span ${vector!.name} was seeded`).toBeDefined();
  return span!;
}

/**
 * The cost the server attributed to the vector seeded under `key`.
 *
 * Asserts a cost is present before returning it: every vector is on a model the
 * price table resolves, so an absent cost is the regression — and a `?? 0` here
 * would turn "this spelling was not read at all" into a comparison between two
 * zeros, which is precisely what this spec exists to catch.
 */
function costOf(
  byName: Map<string, SpanCostRef>,
  seed: BedrockOtlpCacheSpansRef,
  key: string,
): number {
  const span = spanFor(byName, seed, key);
  expect(
    span.totalEstimatedCost,
    `${key} must be priced server-side — an absent cost is a failure, not a zero`,
  ).not.toBeNull();
  return span.totalEstimatedCost!;
}

test.describe(
  'Span cost — Bedrock cached tokens through OTLP ingestion',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'the cache buckets leave the input rate once, and the Converse spellings still price as before',
      { tag: ['@cap:traces.span-model-cost-tokens'] },
      async ({ bedrockOtlpCacheSpans, project, backendClient }) => {
        const byName = await test.step('Read the seeded spans back once all of them are queryable', async () =>
          readSeededSpans(backendClient, project.id, bedrockOtlpCacheSpans));

        await test.step('Ingestion stored each spelling the way its own mapping says', async () => {
          // First by necessity rather than by taste. The four vectors differ in
          // which keys ingestion renames, and a rename is invisible in a cost:
          // a count stored under a name no variant reads prices exactly like a
          // count that was never sent. So the map is pinned before any amount
          // is compared.
          //
          // An equality over the whole map, not a per-key subset: a subset
          // would pass over a write path that stored a normalised duplicate
          // beside each key, and the duplicate is what would make the costs
          // below evidence about the normalisation rather than about the
          // spelling.
          for (const seed of bedrockOtlpCacheSpans.spans) {
            const span = spanFor(byName, bedrockOtlpCacheSpans, seed.key);
            expect(span.model, `model resolved for ${seed.key}`).toBe(BEDROCK_CACHE_MODEL);
            expect(span.provider, `provider resolved for ${seed.key}`).toBe(
              BEDROCK_CACHE_PROVIDER,
            );
            expect(
              span.usage,
              `${seed.key} (${seed.dialect}) must store the usage ingestion maps it to`,
            ).toEqual(seed.storedUsage);
          }
        });

        await test.step('Each vector resolves the hand-computed table amount', async () => {
          // The absolute amounts, which is what pins the arithmetic to the
          // model's own shipped rates rather than merely to itself. Four spans
          // agreeing on wrong numbers would satisfy the delta step below and
          // nothing else.
          for (const seed of bedrockOtlpCacheSpans.spans) {
            expect(
              costOf(byName, bedrockOtlpCacheSpans, seed.key),
              `${seed.key} (${seed.dialect}): ${seed.workings}`,
            ).toBeCloseTo(seed.expectedCost, 9);
          }
        });

        await test.step('The cache costs exactly what the input rate it left is worth', async () => {
          // The claim a reader of the PR cares about, stated as its own
          // assertion: not "the cached vector is cheaper", which a build that
          // billed the cache at some other wrong rate would also satisfy, but
          // cheaper by the exact amount 7,000 tokens moving off $3/M and onto
          // the read and write rates is worth.
          const cached = costOf(byName, bedrockOtlpCacheSpans, BEDROCK_OTEL_GENAI_KEY);
          const uncached = costOf(byName, bedrockOtlpCacheSpans, BEDROCK_NO_CACHE_KEY);

          expect(
            uncached - cached,
            `5,000 read at $0.3/M and 2,000 written at $3.75/M instead of 7,000 at $3/M in — ` +
              `and the two vectors are otherwise the same 17,000-token prompt`,
          ).toBeCloseTo(BEDROCK_CACHE_SAVING, 9);
        });

        await test.step('The Converse spellings land on the cached amount, not on the twin', async () => {
          // What tells "priced the new case right" apart from "stole the old
          // one's spans": the new variant is checked first and matches on a
          // name the Converse variant shares, so a build whose predicate was
          // too broad would route these two down the OTel arm — which treats
          // their input as INCLUDING the cache and would subtract 7,000 tokens
          // that were never in it, landing on the twin's number instead.
          for (const key of ['converse-camelcase', 'undotted-snake']) {
            const cost = costOf(byName, bedrockOtlpCacheSpans, key);
            expect(
              cost,
              `${key} reports an input that EXCLUDES the cache, so nothing may be subtracted from it`,
            ).toBeCloseTo(costOf(byName, bedrockOtlpCacheSpans, BEDROCK_OTEL_GENAI_KEY), 9);
            expect(
              cost,
              `${key} must not be re-read as an OTel-GenAI gross input`,
            ).not.toBeCloseTo(costOf(byName, bedrockOtlpCacheSpans, BEDROCK_NO_CACHE_KEY), 9);
          }
        });

        await test.step("The trace's rolled-up cost is the sum of its spans", async () => {
          const traceCost = await backendClient.getTraceCost(bedrockOtlpCacheSpans.traceId);
          expect(traceCost, 'the trace must report a rolled-up cost').not.toBeNull();
          expect(
            traceCost!,
            'trace total across the four vectors — three at $0.054 and the twin at $0.066',
          ).toBeCloseTo(bedrockOtlpCacheSpans.expectedTraceCost, 9);
        });
      },
    );

    test(
      'the trace panel shows the cached span costing less than its no-cache twin',
      { tag: ['@cap:traces.span-model-cost-tokens'] },
      async ({ bedrockOtlpCacheSpans, project, backendClient, page }) => {
        // Two vectors, not four. These are the two whose rendered amounts
        // DIFFER — $0.05 against $0.06 — and the two Converse controls render
        // the same $0.05 as the first, so driving them would add a third
        // identical chip and assert nothing further about the page.
        const byName = await test.step('The server really priced both vectors before the panel is read for them', async () => {
          // A UI assertion over a seed that was never priced is a test that
          // cannot fail: the chip would simply never appear, and the wait for
          // it would be indistinguishable from a rendering bug.
          await expect
            .poll(
              async () => {
                const spans = await backendClient.listSpanCosts({
                  projectId: project.id,
                  traceId: bedrockOtlpCacheSpans.traceId,
                });
                return spans.filter((s) => s.totalEstimatedCost !== null && s.totalEstimatedCost > 0)
                  .length;
              },
              { timeout: 60_000, intervals: [500, 1_000, 2_000] },
            )
            .toBe(bedrockOtlpCacheSpans.spans.length);

          return readSeededSpans(backendClient, project.id, bedrockOtlpCacheSpans);
        });

        const rendered = [BEDROCK_OTEL_GENAI_KEY, BEDROCK_NO_CACHE_KEY].map((key) => {
          const seed = bedrockOtlpCacheSpans.spans.find((s) => s.key === key);
          expect(seed, `the fixture must seed a '${key}' vector`).toBeDefined();
          return seed!;
        });

        // Stated before the panel is opened, so a change to the seed that made
        // the two amounts render identically fails HERE — with a message about
        // the seed — rather than passing two indistinguishable chip assertions.
        const [cachedText, uncachedText] = rendered.map((seed) =>
          displayedCost(costOf(byName, bedrockOtlpCacheSpans, seed.key)),
        );
        expect(
          cachedText,
          'the point of driving a browser at all is that these two render differently',
        ).not.toBe(uncachedText);

        const logs = new LogsPage(page);

        const panel = await test.step('Open the seeded trace in the Logs panel', async () => {
          await logs.goto(project.id);
          const opened = await logs.openTraceById(bedrockOtlpCacheSpans.traceId);
          await opened.waitForFullyLoaded();
          return opened;
        });

        await test.step('The span tree holds every seeded span before any of them is selected', async () => {
          // Gating on the COUNT rather than on the one node about to be clicked
          // also says the read is scoped the way the amounts below assume: a
          // tree listing the four seeded spans and something else would mean
          // the trace is not what this spec thinks it is. See
          // `waitForSpanTree` for why this needs more than a locator wait.
          await panel.waitForSpanTree(bedrockOtlpCacheSpans.spans.length);
        });

        await test.step('Each span shows the amount the API resolved for it', async () => {
          for (const seed of rendered) {
            await panel.selectSpan(seed.name);
            // Pin the assertions to the span that is actually selected.
            // `selectSpan` only waits for SOME span to be in the URL, and all
            // four of these share a model id — so a click that left the viewer
            // on the previous span would quietly assert the previous span's
            // cost against its own expectation and pass.
            await expect
              .poll(() => new URL(page.url()).searchParams.get('span'), {
                message: `the panel must be showing '${seed.name}' itself, not whichever span was selected before it`,
              })
              .toBe(byName.get(seed.name)!.id);
            await expect(panel.spanModelChip).toContainText(BEDROCK_CACHE_MODEL);
            await expect(
              panel.estimatedCost(
                displayedCost(costOf(byName, bedrockOtlpCacheSpans, seed.key)),
              ),
              `${seed.key} renders its own amount`,
            ).toBeVisible();
          }
        });
      },
    );
  },
);
