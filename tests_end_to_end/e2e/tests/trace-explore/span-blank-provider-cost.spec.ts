import { test, expect, CACHED_TOKENS_KEY } from '@e2e/fixtures';
import type { BlankProviderCostSpansRef } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import { displayedCost, exactCost } from '@e2e/core/money';
import type { BackendClient, SpanCostRef } from '@e2e/core/backend';

/**
 * How a span's PROVIDER reaches the built-in price table (OPIK-8626, opik#10250).
 *
 * 10250 made a span logged with no `provider` read its usage through OpenAI's
 * format, so its cached tokens bill at cache rates. Every backend test for that
 * change asserts `CostSource.ORGANIZATION`, and the 2.4.14 release coverage
 * report flagged the *built-in* half — what every stock deployment uses — as
 * the release's top untested risk, noting that all 16 existing e2e specs on
 * `traces.span-model-cost-tokens` name a provider in their fixture and so never
 * reach the branch.
 *
 * Exploration on staging established that the flagged path does not exist.
 * Built-in prices are keyed by *(model, provider)*; `ModelPriceResolver`
 * returns empty without a provider, which the backend's own test states
 * outright, and `POST /v1/private/model-prices/resolve` answers
 * `{"cost": "0", "cost_source": "none", "lines": []}` for a provider-less
 * `gpt-4o`. So this spec pins the two things that ARE true and observable on a
 * stock deployment, which between them are what a regression here would break:
 *
 *   1. Wherever a provider resolves, the cached-token discount applies on the
 *      built-in path, and applies at exactly the published rate difference.
 *   2. A span with no provider at all is deliberately UNPRICED — and that is
 *      not a general inability to price it, because the identical span prices
 *      in full as soon as the vendor is spelled into the model id.
 *
 * Both halves matter. Assertion 1 alone would not notice a change that started
 * pricing provider-less spans from a built-in row; assertion 2 alone would be
 * satisfied by a build that had stopped pricing anything.
 *
 * The amounts are deliberately absolute, not merely compared. Two spans
 * agreeing on a wrong number would satisfy every comparison here and nothing
 * else, and the money on the Logs page is the one figure in this release that
 * is wrong for weeks before anyone reports it.
 */

/**
 * Every seeded span, by name, once all of them are queryable.
 *
 * The length is asserted as well as the lookup: a read that also returned spans
 * from another trace would still find every seeded one and pass.
 */
async function readSeededSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: BlankProviderCostSpansRef,
): Promise<Map<string, SpanCostRef>> {
  await expect
    .poll(
      async () =>
        (await backendClient.listSpanCosts({ projectId, traceId: seed.traceId })).length,
      {
        message: `all ${seed.spans.length} seeded spans of trace ${seed.traceId} to become queryable`,
        timeout: 60_000,
        intervals: [500, 1_000, 2_000],
      },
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
 * the arithmetic below had to code around, which is the shape that turns a
 * broken seed into a green run.
 */
function spanFor(
  byName: Map<string, SpanCostRef>,
  seed: BlankProviderCostSpansRef,
  key: string,
): SpanCostRef {
  const vector = seed.spans.find((s) => s.key === key);
  expect(vector, `the fixture must seed a '${key}' vector`).toBeDefined();
  const span = byName.get(vector!.name);
  expect(span, `span ${vector!.name} was seeded`).toBeDefined();
  return span!;
}

/**
 * The cost the server attributed to the vector seeded under `key`, asserted
 * present first.
 *
 * Only ever called for a vector the fixture expects to be priced. A `?? 0` here
 * would report an absent cost — which for those vectors is the regression — as
 * a comparison between two zeros.
 */
function costOf(
  byName: Map<string, SpanCostRef>,
  seed: BlankProviderCostSpansRef,
  key: string,
): number {
  const span = spanFor(byName, seed, key);
  expect(
    span.totalEstimatedCost,
    `${key} must be priced server-side — an absent cost is a failure, not a zero`,
  ).not.toBeNull();
  return span.totalEstimatedCost!;
}

/**
 * The toggle the cost-breakdown hover card is behind.
 *
 * `CostBreakdownHoverCard` returns a plain `TooltipWrapper` — the amount and
 * nothing else — unless `model_prices_enabled` is on, so with the toggle off
 * there is no rate table on the page to assert and no way to tell a missing
 * breakdown from a broken one. It defaults to `false` in BOTH halves of the
 * product (`serviceToggles.modelPricesEnabled` in `config.yml`, and the front
 * end's own `DEFAULT_STATE`), so a stock OSS stack never renders the card while
 * staging, where this spec was settled, does.
 *
 * Measured off the deployed build rather than assumed, for the reason
 * `project-home-traces-logged-today.spec.ts` gives about its own toggle: the
 * surface is absent here rather than broken, and a `test.fail()` would turn a
 * correct build with the toggle ON into a red run.
 */
const MODEL_PRICES_TOGGLE = 'model_prices_enabled';

test.describe(
  'Span cost — how the provider reaches the built-in price table',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'a provider-less span resolves no built-in price, while the same usage with a provider is discounted at the published cache rate',
      { tag: ['@cap:traces.span-model-cost-tokens'] },
      async ({ blankProviderCostSpans, project, backendClient }) => {
        // No page. The subject is which price row the backend resolved while
        // pricing each span; the UI renders whatever number came out, so
        // driving a browser here would add a rendering failure mode to an
        // assertion about arithmetic. The rendering of these same four spans is
        // the second test below.
        const seed = blankProviderCostSpans;

        const byName = await test.step('Read the seeded spans back once all of them are queryable', async () =>
          readSeededSpans(backendClient, project.id, seed));

        await test.step('Each span really carries the model, provider and cached-token count its vector is about (seed shape)', async () => {
          // The guard that stops this spec from passing for the wrong reason.
          // Two distinct ways the fixture could lie: a dropped cached-token key
          // prices exactly like the uncached half of its own pair, and a
          // `provider` the backend defaulted or inferred would make the
          // unpriced vector's `null` a statement about something else entirely.
          // Both are read off the stored span before any cost is compared.
          for (const vector of seed.spans) {
            const span = spanFor(byName, seed, vector.key);
            expect(span.model, `model id logged for ${vector.key}`).toBe(vector.model);

            if (vector.provider === undefined) {
              expect(
                span.provider,
                `${vector.key} must have been stored with NO provider, or its price is evidence about a different span than the one this vector describes`,
              ).toBeNull();
            } else {
              expect(span.provider, `provider logged for ${vector.key}`).toBe(vector.provider);
            }

            const usage = span.usage;
            expect(usage, `usage logged for ${vector.key}`).not.toBeNull();
            expect(usage!['prompt_tokens'], `prompt_tokens for ${vector.key}`).toBe(
              seed.promptTokens,
            );
            expect(usage!['completion_tokens'], `completion_tokens for ${vector.key}`).toBe(
              seed.completionTokens,
            );
            if (vector.cachedTokens > 0) {
              expect(
                usage![CACHED_TOKENS_KEY],
                `${vector.key} must really report cached tokens under ${CACHED_TOKENS_KEY}, or its cost is not evidence of anything`,
              ).toBe(vector.cachedTokens);
            } else {
              expect(
                usage![CACHED_TOKENS_KEY],
                `${vector.key} is the uncached half of its pair and must report no cached tokens`,
              ).toBeUndefined();
            }
          }
        });

        await test.step('Every priced vector is billed the hand-computed table amount', async () => {
          // Absolute amounts first: they are what pins the arithmetic to the
          // shipped rates rather than merely to itself.
          for (const vector of seed.spans) {
            if (vector.expectedCost === null) continue;
            expect(
              costOf(byName, seed, vector.key),
              `${vector.key}: ${vector.workings}`,
            ).toBeCloseTo(vector.expectedCost, 6);
          }
        });

        await test.step('Cached prompt tokens buy exactly the published rate difference', async () => {
          // 10250's subject, stated as a comparison between two spans that
          // report identical prompt and completion totals and differ only in
          // the cached count — so a discount of the wrong size, or none,
          // separates them by the wrong amount.
          const cached = costOf(byName, seed, 'provider-cached');
          const plain = costOf(byName, seed, 'provider-plain');
          expect(
            cached,
            'gpt-4o publishes a cache-read rate below its input rate, so the cached span must be strictly cheaper than its uncached twin',
          ).toBeLessThan(plain);
          expect(
            plain - cached,
            'the discount is the cached tokens at the difference between the input and cache-read rates',
          ).toBeCloseTo(
            (seed.cachedTokens * (seed.inputRatePerMillion - seed.cacheReadRatePerMillion)) / 1e6,
            6,
          );
        });

        await test.step('With no provider at all, the identical usage resolves no price whatsoever', async () => {
          // The deliberate absence, pinned. This is shipped behaviour, not a
          // reproduced defect: built-in rows are keyed by (model, provider).
          // What would break it is a change that started resolving a built-in
          // row without a provider — which is precisely the "untested built-in
          // path" the release report named, and which nothing else in the
          // estate would notice.
          const span = spanFor(byName, seed, 'no-provider');
          expect(
            span.totalEstimatedCost,
            'a provider-less span must come back with NO cost — built-in prices are keyed by (model, provider), so resolution finds nothing to bill it at',
          ).toBeNull();
        });

        await test.step('That absence is about the provider, not about the span: the vendor prefix prices it in full', async () => {
          // Without this, "no price" is indistinguishable from "this build
          // prices nothing". `prefixed-model` differs from `no-provider` in
          // one character sequence — the `openai/` the model id carries — and
          // comes out at the full cached amount.
          const prefixed = costOf(byName, seed, 'prefixed-model');
          expect(
            prefixed,
            'the openai/ prefix resolves the provider, so this span bills identically to the one that named the provider outright',
          ).toBeCloseTo(costOf(byName, seed, 'provider-cached'), 6);
        });

        await test.step("The trace's rolled-up cost is the sum of the spans that resolved a price", async () => {
          // Also says the unpriced span contributed nothing rather than
          // poisoning the roll-up for the whole trace.
          const traceCost = await backendClient.getTraceCost(seed.traceId);
          expect(traceCost, 'the trace must report a rolled-up cost').not.toBeNull();
          expect(traceCost!, 'trace total across every priced span').toBeCloseTo(
            seed.expectedTraceCost,
            6,
          );
        });
      },
    );

    test(
      'the Logs Spans column renders each resolved price, a dash where none resolved, and the cache-read line in its breakdown',
      { tag: ['@cap:traces.span-model-cost-tokens'] },
      async ({ blankProviderCostSpans, project, backendClient, page }) => {
        const seed = blankProviderCostSpans;

        const byName = await test.step('The server really priced the spans this view is read for', async () => {
          // A UI assertion over a seed that never got priced is a test that
          // cannot fail: the amounts below would simply never appear, and any
          // wait for them would be indistinguishable from a rendering bug.
          const pricedVectors = seed.spans.filter((s) => s.expectedCost !== null);
          await expect
            .poll(
              async () => {
                const spans = await backendClient.listSpanCosts({
                  projectId: project.id,
                  traceId: seed.traceId,
                });
                return spans.filter((s) => (s.totalEstimatedCost ?? 0) > 0).length;
              },
              {
                message: 'every vector that must be priced to have been priced server-side',
                timeout: 60_000,
                intervals: [500, 1_000, 2_000],
              },
            )
            .toBe(pricedVectors.length);

          // Read back for the span ids, which are what pin each cell lookup
          // below to the row it is supposed to be about.
          return readSeededSpans(backendClient, project.id, seed);
        });

        const logs = new LogsPage(page);

        await test.step('Open the project’s Logs Spans view with the whole seed on one page', async () => {
          await logs.gotoSpans(project.id, { size: 100 });
          // Polled on the footer rather than on a row appearing: the Traces and
          // Spans views share one table, so "some row is visible" is satisfied
          // by whichever view rendered first.
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: 'the Spans view to report exactly the seeded spans',
              timeout: 90_000,
            })
            .toBe(seed.spans.length);
          expect(await logs.activeLogsTab(), 'the Spans table is the one on screen').toBe('spans');
        });

        /**
         * The two breakdown steps, run only where the card exists at all.
         *
         * Gated as a PAIR, deliberately. The second step asserts the absence of
         * a card for the unpriced span, and its own comment explains that the
         * absence is only evidence because the card has just been seen to open
         * for a priced one — so with the toggle off it would pass vacuously,
         * which is a false green rather than a saving. The column assertions
         * above are not gated: they render on every deployment and are this
         * test's deployment-independent half.
         */
        const modelPricesEnabled = await backendClient.isFeatureToggleEnabled(MODEL_PRICES_TOGGLE);
        const breakdownStep = async (
          title: string,
          body: () => Promise<void>,
        ): Promise<void> => {
          if (modelPricesEnabled) return test.step(title, body);
          // Reported as a skipped step rather than silently not run, so the
          // trace and the Allure timeline say which assertions this deployment
          // did not make and why.
          return test.step.skip(
            `${title} — skipped: this deployment reports ${MODEL_PRICES_TOGGLE} as off, so the breakdown card never renders`,
            async () => {},
          );
        };

        await test.step('Each span’s Estimated cost cell renders what the server resolved for it', async () => {
          for (const vector of seed.spans) {
            const spanId = byName.get(vector.name)!.id;
            const amount = logs.costCellAmount(spanId);
            // Exactly one match, not `.first()`: an ambiguous lookup must fail
            // loudly rather than quietly assert on some other row's cost.
            await expect(
              amount,
              `the Spans table renders exactly one Estimated cost cell for ${vector.key}`,
            ).toHaveCount(1);
            if (vector.expectedCost === null) {
              // `formatCost` names no amount at or below zero, so the assertion
              // is that no dollar figure renders — not that some placeholder
              // string does.
              await expect(
                amount,
                `${vector.key} resolved no price, so its cell must name no amount`,
              ).toHaveText('-');
            } else {
              await expect(
                amount,
                `${vector.key} renders the floored-to-cents form of ${vector.expectedCost}`,
              ).toHaveText(displayedCost(vector.expectedCost));
            }
          }
        });

        await breakdownStep('Hovering the cached span’s cost shows the exact rate line the discount came from', async () => {
          // The hover card is the sharpest oracle in this release: it renders
          // the full breakdown the server resolved, so it catches a cache-read
          // line that silently stopped being applied while the TOTAL still
          // looked like an ordinary dollar amount. The Logs cell floors to
          // cents ($0.53 for $0.5375) and would not move at all for a small
          // mis-rate; the card shows the rate, the token split and the exact
          // total.
          const cachedVector = seed.spans.find((s) => s.key === 'provider-cached')!;
          const spanId = byName.get(cachedVector.name)!.id;

          const card = await logs.openCostBreakdown(spanId);

          await expect(
            card.getByText(exactCost(cachedVector.expectedCost!), { exact: true }),
            'the card names the exact unfloored total the server resolved',
          ).toBeVisible();
          await expect(
            card.getByText(`${cachedVector.model} · ${cachedVector.provider}`, { exact: true }),
            'the card is the breakdown for this span’s own model and provider',
          ).toBeVisible();

          const lines = await logs.readCostBreakdownLines();
          // Asserted as the WHOLE line set, not by finding the cache-read row
          // in it: a card that also carried a line it should not have — a cache
          // WRITE charge on a span that only read, say — would satisfy a
          // find-and-compare and is exactly the kind of over-billing this
          // oracle exists to catch.
          expect(lines, 'the breakdown names input, cache read and output, and nothing else').toEqual(
            [
              {
                field: 'Input',
                tokens: (seed.promptTokens - seed.cachedTokens).toLocaleString('en-US'),
                rate: `$${seed.inputRatePerMillion.toFixed(2)}`,
                cost: exactCost(
                  ((seed.promptTokens - seed.cachedTokens) * seed.inputRatePerMillion) / 1e6,
                ),
              },
              {
                field: 'Cache read',
                tokens: seed.cachedTokens.toLocaleString('en-US'),
                rate: `$${seed.cacheReadRatePerMillion.toFixed(2)}`,
                cost: exactCost((seed.cachedTokens * seed.cacheReadRatePerMillion) / 1e6),
              },
              {
                field: 'Output',
                tokens: seed.completionTokens.toLocaleString('en-US'),
                rate: `$${seed.outputRatePerMillion.toFixed(2)}`,
                cost: exactCost((seed.completionTokens * seed.outputRatePerMillion) / 1e6),
              },
            ],
          );
        });

        await breakdownStep('The provider-less span offers no breakdown at all, because there is no price behind it', async () => {
          // The UI half of the unpriced vector. `CostBreakdownHoverCard` falls
          // back to a plain tooltip when the target's cost is not positive, so
          // the absence of the card is the rendered consequence of the absent
          // price — and it is asserted after the card HAS been seen to open for
          // a priced span, so "no card" cannot pass by the feature being off.
          await logs.closeCostBreakdown();

          const unpricedVector = seed.spans.find((s) => s.expectedCost === null)!;
          const spanId = byName.get(unpricedVector.name)!.id;
          await logs.costCellAmount(spanId).hover();
          await expect(
            logs.costBreakdownCard,
            'a span that resolved no price must not offer a rate breakdown',
          ).toBeHidden({ timeout: 10_000 });
        });
      },
    );
  },
);
