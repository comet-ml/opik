import { test, expect } from '@e2e/fixtures';
import type { SpanCostMergeSpansRef, SpanCostMergeVector } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import { displayedCost } from '@e2e/core/money';
import type { BackendClient, SpanCostRef } from '@e2e/core/backend';

/**
 * Which of a span's two writes owns its stored cost, and whether that cost is
 * labelled as Opik-priced (OPIK-8626 / opik#9359).
 *
 * A span can be written by `POST /v1/private/spans` and
 * `PATCH /v1/private/spans/{id}` in either order — an SDK that flushes an
 * update before the create is ordinary, not exotic — and `SpanDAO` resolves the
 * stored `total_estimated_cost` and `total_estimated_cost_version` with a
 * `multiIf` over the old row and the new one. opik#9359 rewrote both sides of
 * that merge, on by default and reachable on a fresh OSS install over the REST
 * API alone.
 *
 * ## What was wrong, and why nothing caught it
 *
 * Two changes, each silently wrong in the way a cost can be:
 *
 * 1. A cost of **0** arriving on an update was discarded. `PARTIAL_INSERT`
 *    resolved `multiIf(new > 0, new, old > 0, old, new)`, so an update that
 *    zeroed a span's cost left the previous amount in place and the page went on
 *    showing it. The post-create `UPDATE` path already honoured the 0, so the
 *    two write orders disagreed depending on which request a producer happened
 *    to send first.
 *
 * 2. A cost the **client** sent was stamped with the version of a price the
 *    server resolved alongside it. The stamp decides real behaviour rather than
 *    display: `isManualCost` is exactly "a cost with a blank version", so a
 *    client cost mislabelled `1.1` becomes a cost a later update is allowed to
 *    recompute — it mis-prices the span on a subsequent write, not on this one.
 *    `grep -rn total_estimated_cost_version e2e/` returned nothing before this
 *    spec: whether a cost was Opik-priced or client-set was asserted nowhere.
 *
 * Nothing in the estate could reach either. Every cost spec here asserts what
 * the server resolves AT CREATION from `usage` — `span-cost-resolution`,
 * `span-new-provider-pricing`, `openrouter-span-cost` and the cache vectors all
 * send `usage` and no cost, deliberately — and `backendClient.updateSpan` could
 * not send a cost at all.
 *
 * ## Why `update-span-api` and not `span-model-cost-tokens`
 *
 * The subject is what a span's WRITES leave in the row, not what the price
 * table resolves. `span-model-cost-tokens` is server-side price resolution over
 * hand-seeded spans, and it is already `covered: true`, so filing this there
 * would record no coverage while retiring the question. `update-span-api` is
 * the span counterpart of `update-trace-api` — "what a span update has to get
 * right" — and a cost that survives, or fails to survive, the create beside it
 * is exactly that. The taxonomy already draws this line for the same endpoint
 * (see the comment above `otel-project-routing`).
 *
 * The UI test carries the same key because it reads that same stored answer
 * back through the page rather than claiming a surface of its own: the fixture
 * writes over the API, and the Logs cost column and *Total cost* card are where
 * a user would have seen the pre-9359 amount.
 *
 * ## Deterministic
 *
 * No provider key, no LLM and no wall-clock dependence. Four of the six amounts
 * are numbers the client itself sent, so the server may not alter them at all;
 * the other two are the shipped price table's own answer for one model at one
 * usage. Each vector is a fixed program of REST writes over an id the fixture
 * mints — see the fixture for the three pairs and what each discriminates.
 *
 * ## Not this spec's question
 *
 * The custom-model-prices half of opik#9359 — `/v1/private/model-prices`, the
 * organization price layer, and the `1.1;o<n>` / `1.1;b<fingerprint>` /
 * `1.1;fb` stamps. All of it sits behind `TOGGLE_MODEL_PRICES_ENABLED`, which
 * defaults to false: the endpoints answer `503 Custom model prices are
 * disabled` and `layersFor()` short-circuits to `BUILT_IN_ONLY`. What this spec
 * does pin from that side is the toggle-OFF contract — a server-priced span is
 * stamped plain `1.1` with no suffix, exactly as before.
 */

/** The vector seeded under `key`, asserted present before it is used. */
function vectorFor(seed: SpanCostMergeSpansRef, key: string): SpanCostMergeVector {
  const vector = seed.vectors.find((v) => v.key === key);
  expect(vector, `the fixture must seed a '${key}' vector`).toBeDefined();
  return vector!;
}

/** What the server stored for one vector, as the by-id read answers it. */
interface StoredCost {
  cost: number | null;
  version: string | null;
}

/**
 * One vector's stored cost and version, read by id once the row has settled.
 *
 * Polled rather than read once, and polled for the vector's own EXPECTATION.
 * QA on 2.4.4 staging: this file was proven on a local build, where one read
 * after the last write is enough. On the cloud deployment the by-id read is not
 * immediately consistent with it — the writes are sequential and awaited, but
 * the row a read resolves can still be the previous one for a beat, so
 * `zero-after-create` came back at $5 and settled to no cost a moment later.
 * Waiting for the expected pair keeps that from being flake; it does not weaken
 * the assertion, because a merge that never produces the pair times out and
 * fails with the last value it saw. Every write of every vector is sent before
 * the fixture hands over, so there is no write still in flight that could make
 * a wrong value transiently correct.
 *
 * Asserts the span is readable first: an absent span would otherwise surface as
 * "no cost", which is the expected answer for two of the six vectors — so a
 * span that never landed would pass for a cost correctly cleared.
 */
async function readStored(
  backendClient: BackendClient,
  vector: SpanCostMergeVector,
): Promise<StoredCost> {
  const read = async (): Promise<StoredCost> => {
    const payload = await backendClient.getSpanPayload(vector.id);
    expect(
      payload,
      `the '${vector.key}' span ${vector.id} is readable by id — an absent span reads as "no cost", ` +
        'which is a correct answer for other vectors here',
    ).not.toBeNull();
    return {
      cost: payload!.totalEstimatedCost,
      version: payload!.totalEstimatedCostVersion,
    };
  };

  let last = await read();
  const deadline = Date.now() + 30_000;
  while (
    Date.now() < deadline &&
    !(last.cost === vector.expectedCost && last.version === vector.expectedCostVersion)
  ) {
    await new Promise((r) => setTimeout(r, 500));
    last = await read();
  }
  return last;
}

/**
 * Assert one vector stored exactly what its write program says it must.
 *
 * The branch is on the EXPECTATION, never on the observed value: "no cost" and
 * "this amount" are different assertions, and collapsing them (`?? 0`, or an
 * `if (cost != null)`) is what would let an absent cost pass for a zero one.
 * The version is asserted in both cases — including for the vectors whose
 * expected version is the blank one the API answers by omitting the key, which
 * is the whole claim of the `client-cost` pair.
 */
function expectStored(vector: SpanCostMergeVector, stored: StoredCost): void {
  if (vector.expectedCost === null) {
    expect(
      stored.cost,
      `${vector.key} must carry no cost at all — ${vector.workings}`,
    ).toBeNull();
  } else {
    expect(
      stored.cost,
      `${vector.key} must carry a cost — ${vector.workings}`,
    ).not.toBeNull();
    expect(stored.cost!, `${vector.key} cost — ${vector.workings}`).toBeCloseTo(
      vector.expectedCost,
      9,
    );
  }
  expect(
    stored.version,
    `${vector.key} total_estimated_cost_version — ${vector.workings}`,
  ).toBe(vector.expectedCostVersion);
}

/**
 * Every seeded span by vector key, once all six are queryable through the
 * listing.
 *
 * The population is pinned as well as the lookup. Two vectors are asserted to
 * carry NO cost, which is also what a span that never landed looks like, so
 * reading the whole set first is what tells those apart — and the UI half
 * compares the rendered rows against this same set.
 */
async function readSeededSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: SpanCostMergeSpansRef,
): Promise<Map<string, SpanCostRef>> {
  await expect
    .poll(
      async () => (await backendClient.listSpanCosts({ projectId, traceId: seed.traceId })).length,
      {
        timeout: 60_000,
        intervals: [500, 1_000, 2_000],
        message:
          `all ${seed.vectors.length} seeded spans of trace ${seed.traceId} to become queryable ` +
          '— a count stuck below that is span ingestion still catching up, not a merge answer',
      },
    )
    .toBe(seed.vectors.length);

  const spans = await backendClient.listSpanCosts({ projectId, traceId: seed.traceId });
  expect(spans, 'the trace carries exactly the seeded spans').toHaveLength(seed.vectors.length);
  const byName = new Map(spans.map((s) => [s.name, s]));
  const byKey = new Map<string, SpanCostRef>();
  for (const vector of seed.vectors) {
    const span = byName.get(vector.name);
    expect(span, `the '${vector.key}' span was seeded under ${vector.name}`).toBeDefined();
    byKey.set(vector.key, span!);
  }
  return byKey;
}

test.describe('Span cost merge — CUJ', { tag: ['@t2-cuj', '@area:traces'] }, () => {
  /** Fourteen seeding writes, then an ingestion poll per test. */
  test.slow();

  test(
    'a cost of 0 on an update that arrives before the create is the cost the span keeps',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostMergeSpans, backendClient }) => {
      // No page. The subject is what the merge wrote, and the page is read for
      // it in the last test of this file — driving a browser here would add a
      // rendering failure mode to an assertion about a write.
      const zero = vectorFor(spanCostMergeSpans, 'zero-before-create');
      const five = vectorFor(spanCostMergeSpans, 'five-before-create');

      await test.step('The two vectors differ by exactly one write (seed shape)', async () => {
        // The precondition the comparison rests on. If the pair differed in
        // anything else, "one carries no cost and the other carries $5" would
        // be a claim about that difference rather than about the zeroing
        // update — and this is checkable rather than merely stated.
        const zeroing = zero.writes.filter((w) => w.op === 'update' && w.cost === 0);
        expect(zeroing, `${zero.key} sends exactly one cost-0 update`).toHaveLength(1);
        expect(
          zero.writes.filter((w) => !(w.op === 'update' && w.cost === 0)),
          `${zero.key} is ${five.key} plus that one update, and identical otherwise`,
        ).toEqual(five.writes);
      });

      await test.step('The control proves a cost can be stored through this write order', async () => {
        // Asserted BEFORE the zero vector, deliberately. A seed whose
        // pre-create PATCH never stored anything would leave both spans
        // costless, and the test below would pass having observed nothing.
        expectStored(five, await readStored(backendClient, five));
      });

      await test.step('The zeroing update is the one that stuck', async () => {
        // Pre-9359 this span read $5: `PARTIAL_INSERT` resolved
        // `multiIf(new > 0, new, old > 0, old, new)`, so the 0 lost to the
        // amount already stored and the span kept a cost its producer had
        // cleared.
        expectStored(zero, await readStored(backendClient, zero));
      });
    },
  );

  test(
    'a zero cost clears the span whichever side of the create the update arrives on',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostMergeSpans, backendClient }) => {
      const pairs = [
        { before: 'zero-before-create', after: 'zero-after-create' },
        { before: 'five-before-create', after: 'five-after-create' },
      ];

      await test.step('Each pair sends the same updates around a create, in opposite orders (seed shape)', async () => {
        // What makes the agreement below a statement about the two SQL paths
        // rather than about two unrelated spans: `PARTIAL_INSERT` runs when the
        // create is last, `UPDATE` when it is first, and the updates either
        // side of it are identical.
        for (const pair of pairs) {
          const before = vectorFor(spanCostMergeSpans, pair.before);
          const after = vectorFor(spanCostMergeSpans, pair.after);
          expect(
            before.writes[before.writes.length - 1],
            `${before.key} sends its create last, so the merge is PARTIAL_INSERT`,
          ).toEqual({ op: 'create', priced: false });
          expect(
            after.writes[0],
            `${after.key} sends its create first, so the merge is UPDATE`,
          ).toEqual({ op: 'create', priced: false });
          expect(
            after.writes.filter((w) => w.op === 'update'),
            `${after.key} and ${before.key} send the same updates`,
          ).toEqual(before.writes.filter((w) => w.op === 'update'));
        }
      });

      await test.step('Both write orders stored what their writes say, and stored the same thing', async () => {
        for (const pair of pairs) {
          const before = vectorFor(spanCostMergeSpans, pair.before);
          const after = vectorFor(spanCostMergeSpans, pair.after);
          const storedBefore = await readStored(backendClient, before);
          const storedAfter = await readStored(backendClient, after);
          // Both sides absolutely, then against each other. The equality alone
          // would be satisfied by two spans that were both wrong in the same
          // way — which is precisely what the pre-9359 build was not, and so
          // precisely the shape a regression could take.
          expectStored(before, storedBefore);
          expectStored(after, storedAfter);
          expect(
            storedAfter,
            `${after.key} and ${before.key} differ only in when their create arrived, so the ` +
              'stored cost and version must agree — the point of opik#9359 is that the two ' +
              'write orders no longer disagree',
          ).toEqual(storedBefore);
        }
      });
    },
  );

  test(
    'a client-set cost survives the create that could have priced it, unstamped',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostMergeSpans, project, backendClient }) => {
      const client = vectorFor(spanCostMergeSpans, 'client-cost');
      const builtIn = vectorFor(spanCostMergeSpans, 'built-in');

      const byKey = await test.step(
        'Read the seeded spans back once all of them are queryable',
        async () => readSeededSpans(backendClient, project.id, spanCostMergeSpans),
      );

      await test.step('Both spans log the same model, provider and usage (seed shape)', async () => {
        // The precondition: the server could have priced either of these two at
        // the same amount, so the only thing that distinguishes them is that
        // one had a cost of its own before its create arrived. Read back off
        // the server rather than trusted from the fixture, because a seed that
        // dropped `model` or `usage` in transit would make "the client's cost
        // survived" a claim about a span nothing could have priced.
        for (const vector of [client, builtIn]) {
          const span = byKey.get(vector.key)!;
          expect(span.model, `model logged for ${vector.key}`).toBe(spanCostMergeSpans.model);
          expect(span.provider, `provider logged for ${vector.key}`).toBe(
            spanCostMergeSpans.provider,
          );
          expect(span.usage, `usage logged for ${vector.key}`).toEqual(spanCostMergeSpans.usage);
        }
      });

      await test.step('The client cost and the table price are different amounts', async () => {
        // The discriminator for the two assertions below. If the client had
        // sent the amount the table resolves, "the client's cost won" and "the
        // table's price won" would be the same observation.
        expect(
          spanCostMergeSpans.clientCost,
          'the cost the client sends must differ from what the table prices this model at, or ' +
            'neither assertion below can tell which side won',
        ).not.toBeCloseTo(spanCostMergeSpans.builtInCost, 9);
      });

      await test.step("The client's cost survived the create, with a blank version", async () => {
        // Both halves matter and they fail independently. The amount says the
        // create did not overwrite the cost; the blank version says the span is
        // still marked as client-priced, which is what `isManualCost` reads to
        // decide whether a later update may recompute it. Pre-9359 `INSERT`
        // took the version from whichever side had one, so this span carried
        // the create's `1.1` — the client's amount under Opik's label.
        expectStored(client, await readStored(backendClient, client));
      });

      await test.step('Its sibling with no client cost is priced by the table and stamped plain 1.1', async () => {
        // The control, and the toggle-off contract in one. The amount is the
        // shipped table's own answer, which is what says the pricing path still
        // runs for a span that left it to the server; the version is asserted
        // as the bare string, so a `;o<n>`/`;b<fingerprint>`/`;fb` suffix —
        // meaning the organization price layer had been reached on an install
        // where `TOGGLE_MODEL_PRICES_ENABLED` is off — fails here.
        expectStored(builtIn, await readStored(backendClient, builtIn));
      });
    },
  );

  test(
    'the Logs Spans cost column and the Total cost card report what the merge stored',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostMergeSpans, project, backendClient, page }) => {
      const logs = new LogsPage(page);

      await test.step('The server really stored the six merge answers before the page is read for them', async () => {
        // A UI assertion over a seed that never merged as expected is a test
        // that cannot fail: the amounts would simply never appear and any wait
        // for them would be indistinguishable from a rendering bug. Every
        // vector is pinned at the API first, so a failure here names the write
        // path and a failure below names the page.
        for (const vector of spanCostMergeSpans.vectors) {
          expectStored(vector, await readStored(backendClient, vector));
        }
      });

      await test.step('The trace rolls the stored costs up to the total the card must show', async () => {
        // The aggregate the page renders, read at the API first for the same
        // reason. Pre-9359 it was $5 higher — `zero-before-create` kept the
        // cost its zeroing update should have cleared — and still a perfectly
        // ordinary-looking figure, which is why the number is asserted rather
        // than its presence.
        const traceCost = await backendClient.getTraceCost(spanCostMergeSpans.traceId);
        expect(traceCost, 'the trace must report a rolled-up cost').not.toBeNull();
        expect(
          traceCost!,
          `$${spanCostMergeSpans.keptCost} x 2 kept + $${spanCostMergeSpans.clientCost} client ` +
            `+ $${spanCostMergeSpans.builtInCost} table-priced, with nothing from the two ` +
            'spans whose cost was cleared',
        ).toBeCloseTo(spanCostMergeSpans.expectedTotalCost, 9);
      });

      const priced = spanCostMergeSpans.vectors.filter((v) => v.expectedCost !== null);
      const cleared = spanCostMergeSpans.vectors.filter((v) => v.expectedCost === null);

      await test.step('The stored amounts render as three distinct strings (and two render none)', async () => {
        // What makes the per-row assertions below discriminating: a column
        // wired to one row's value, or to a constant, cannot satisfy three
        // different cells. Three and not four, deliberately — the two
        // kept-cost vectors are meant to render the SAME amount, since that is
        // what "both write orders agree" means at the surface.
        expect(priced, 'four of the six vectors carry a cost').toHaveLength(4);
        expect(cleared, 'two of the six carry none').toHaveLength(2);
        const rendered = priced.map((v) => displayedCost(v.expectedCost!));
        expect(
          new Set(rendered).size,
          `the priced vectors must render as three distinct strings, got ${JSON.stringify(rendered)}`,
        ).toBe(3);
      });

      await test.step('Open Logs in its Spans view over the window the spans were written in', async () => {
        await logs.gotoSpans(project.id, {
          timeRange: spanCostMergeSpans.timeRangePreset,
          size: 100,
        });
        // Gates on the count card rather than on the table: the cards are a
        // separate query from the rows, and reading the cost card before this
        // one resolves would compare against its placeholder.
        await expect(
          logs.metricsCardValue('count'),
          'the Spans count card resolves to the six seeded spans',
        ).toHaveText(String(spanCostMergeSpans.vectors.length), { timeout: 60_000 });
      });

      await test.step('The table renders exactly the six seeded spans', async () => {
        // Addressed by id below, so the rows have to be the seeded ones: a cell
        // lookup against a table that had dropped a row, or listed a span from
        // elsewhere in the project, would otherwise pass on the rows it found.
        const rendered = await logs.readRowIdsOnPage();
        expect(
          [...rendered].sort(),
          'the Spans table lists the seeded spans and nothing else',
        ).toEqual(spanCostMergeSpans.vectors.map((v) => v.id).sort());
      });

      await test.step('Each row names the amount the merge stored for it', async () => {
        for (const vector of priced) {
          const cell = logs.estimatedCostCell(vector.id);
          await expect(
            cell,
            `exactly one Estimated cost cell for the '${vector.key}' span`,
          ).toHaveCount(1);
          // Matched as the node whose OWN text is the amount, exactly, rather
          // than as the cell's text content: where the Ollie assistant bridge
          // is up the cell also holds a hover "Explain" trigger, so a
          // whole-cell match reads "$5Explain" and fails for a reason that has
          // nothing to do with the cost. Exact also keeps `$5` from passing for
          // `$5.5`.
          await expect(
            cell.getByText(displayedCost(vector.expectedCost!), { exact: true }),
            `the '${vector.key}' row names ${displayedCost(vector.expectedCost!)} exactly once — ` +
              vector.workings,
          ).toHaveCount(1);
        }
      });

      await test.step('The rows whose cost was cleared name no amount at all', async () => {
        for (const vector of cleared) {
          const cell = logs.estimatedCostCell(vector.id);
          await expect(
            cell,
            `exactly one Estimated cost cell for the '${vector.key}' span`,
          ).toHaveCount(1);
          // Asserted as the absence of an AMOUNT rather than as a literal "-":
          // `formatCost` happens to render its `noValue` dash, but a dash is a
          // default that could reasonably become an em dash or a blank. The
          // step above is what makes this discriminating — the same column
          // rendered three amounts a moment ago, so "no amount" cannot be
          // explained by the locator never matching anything. Matched on `$`
          // followed by a digit so the `<$0.01` floor marker counts as an
          // amount too: a span rendering it has been priced, just below the
          // threshold.
          await expect(
            cell.getByText(/\$\d/),
            `the '${vector.key}' row must name no dollar amount — ${vector.workings}`,
          ).toHaveCount(0);
        }
      });

      await test.step('The Total cost card is the sum of the stored costs', async () => {
        // The aggregate a user scans before opening anything, and a separate
        // read from the rows (`kpi-cards`, not the spans listing). Asserted
        // against the literal the API was just shown to report, so a card wired
        // to the wrong metric or a sum that counted a cleared cost fails.
        await expect(
          logs.metricsCardValue('total_cost'),
          'the Total cost card sums the four priced spans and nothing else',
        ).toHaveText(displayedCost(spanCostMergeSpans.expectedTotalCost));
      });
    },
  );
});
