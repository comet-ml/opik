import { test, expect } from '@e2e/fixtures';
import type { SpanCostRepriceSpansRef, SpanRepriceVector } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import { displayedCost } from '@e2e/core/money';
import type { BackendClient } from '@e2e/core/backend';

/**
 * Whether an UPDATE that carries no cost of its own can destroy one the server
 * already resolved (OPIK-8626 / opik#9359).
 *
 * `SpanDAO`'s cost merge was rewritten from *"the stored non-zero cost wins"*
 * to *"the update's value wins, even at 0"* — deliberately, so a genuine
 * free-tier 0 can be stored. The release report's manual verification item 2
 * is about what that costs: the failure mode is a correct cost overwritten by
 * an ordinary end-of-span update, and the old amount is gone. A page showing
 * `-` where it showed `$6` is not an error anyone is paged for.
 *
 * ## What this covers that `span-cost-update-merge.spec.ts` does not
 *
 * That spec is the other half of the same PR, and the two are disjoint by
 * construction. Every update it sends carries an explicit
 * `total_estimated_cost` — it is about which SIDE of the merge owns a cost two
 * writes both state. Every update here carries pricing INPUTS or nothing at
 * all, which is the shape no spec could reach: `backendClient.updateSpan` had
 * no `model`/`provider`/`usage` parameters at all before this one, and its own
 * comment said so ("an update that re-prices a span is a different question
 * from this one"). It is also the shape every real SDK sends, since a span that
 * ends after it started is ordinary rather than exotic.
 *
 * Four vectors, all starting from the same server-priced create so the second
 * write is the single variable:
 *
 *  1. the ordinary end-of-span PATCH — an output and an `end_time`, nothing
 *     else. The cost and its `1.1` stamp must both survive it.
 *  2. a PATCH re-sending the model with every token count at 0, so re-pricing
 *     resolves to nothing. A price that cannot be resolved must not wipe one
 *     that was.
 *  3. a PATCH whose `total_estimated_cost` is an explicit 0 — the free-tier
 *     branch, which must win over the server's own price and clear the stamp
 *     with it. The control for 2: the same final state reached deliberately.
 *  4. a create carrying the CLIENT's cost beside the model and usage, then a
 *     PATCH re-sending both. The client's amount must survive and keep its
 *     BLANK version, so a later update is still allowed to leave it alone.
 *
 * ## Why `update-span-api`
 *
 * The subject is what a span's WRITES leave in the row, not what the price
 * table resolves from a `usage` map. `span-model-cost-tokens` is the latter and
 * already reads `covered: true`, so filing this there would record no coverage
 * while retiring the question. `update-span-api` is "what a span update has to
 * get right", and a server-resolved cost that survives — or fails to survive —
 * the update beside it is exactly that. The UI test carries the same key
 * because it reads that same stored answer back through the page rather than
 * claiming a surface of its own.
 *
 * ## Deterministic
 *
 * No provider key, no LLM, no wall-clock dependence. Two of the four amounts
 * are numbers the client itself sent, so the server may not alter them at all;
 * the other two are the shipped price table's own answer for one model at one
 * usage ($1/M in + $5/M out over 1M/1M = $6.00 exactly).
 *
 * ## Not this spec's question
 *
 * The organization-prices half of opik#9359 — `/v1/private/model-prices`, the
 * price layers, and the `1.1;o<n>` / `1.1;b<fingerprint>` / `1.1;fb` stamps.
 * All of it sits behind `TOGGLE_MODEL_PRICES_ENABLED`, which defaults to false.
 * What this does pin from that side is the toggle-OFF contract: a
 * server-priced span is stamped plain `1.1`, with no suffix.
 */

/** The vector seeded under `key`, asserted present before it is used. */
function vectorFor(seed: SpanCostRepriceSpansRef, key: string): SpanRepriceVector {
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
 * On a cloud deployment the by-id read is not immediately consistent with the
 * last write of a program — the writes are sequential and awaited, but the row
 * a read resolves can still be the previous one for a beat, which shows up as a
 * cost that is right a moment later. Waiting for the expected pair is what
 * keeps that from being flake; it does not weaken the assertion, because a
 * merge that never produces the pair times out and fails with the last value it
 * saw. Every write of every vector is already sent before the fixture hands
 * over, so there is no write still in flight that could make a wrong value
 * transiently correct.
 *
 * The span is asserted readable first: an absent span would otherwise surface
 * as "no cost", which is the expected answer for one of the four vectors — so a
 * span that never landed would pass for a cost correctly cleared.
 */
async function readStored(
  backendClient: BackendClient,
  vector: SpanRepriceVector,
): Promise<StoredCost> {
  const read = async (): Promise<StoredCost> => {
    const payload = await backendClient.getSpanPayload(vector.id);
    expect(
      payload,
      `the '${vector.key}' span ${vector.id} is readable by id — an absent span reads as "no ` +
        'cost", which is a correct answer for another vector here',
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
 * is the whole claim of `client-cost-then-reprice`.
 */
function expectStored(vector: SpanRepriceVector, stored: StoredCost): void {
  if (vector.expectedCost === null) {
    expect(
      stored.cost,
      `${vector.key} must carry no cost at all — ${vector.workings}`,
    ).toBeNull();
  } else {
    expect(stored.cost, `${vector.key} must carry a cost — ${vector.workings}`).not.toBeNull();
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

test.describe('Span cost survives a re-pricing update — CUJ', { tag: ['@t2-cuj', '@area:traces'] }, () => {
  /** Eight seeding writes, then a settle poll per vector. */
  test.slow();

  test(
    'an update that says nothing about the cost leaves the resolved cost and its stamp alone',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostRepriceSpans, backendClient }) => {
      // No page. The subject is what the merge wrote, and the page is read for
      // it in the last test of this file — driving a browser here would add a
      // rendering failure mode to an assertion about a write.
      const ended = vectorFor(spanCostRepriceSpans, 'priced-then-end');
      const zeroUsage = vectorFor(spanCostRepriceSpans, 'priced-then-zero-usage');

      await test.step('Both vectors were created by the same priced POST (seed shape)', async () => {
        // The precondition everything below rests on, and checkable rather
        // than merely stated: if the two creates differed, "both kept $6"
        // would be a claim about the creates rather than about the updates.
        for (const vector of [ended, zeroUsage]) {
          expect(
            vector.writes[0],
            `${vector.key} is created by a POST carrying the model and the real usage, and no cost`,
          ).toEqual({ op: 'create', pricingInputs: 'real' });
          expect(vector.writes, `${vector.key} is exactly a create then one update`).toHaveLength(2);
        }
        expect(
          ended.writes[1],
          'priced-then-end sends the ordinary end-of-span PATCH: an end_time and an output, no ' +
            'cost and no pricing inputs',
        ).toEqual({ op: 'update', pricingInputs: 'none', ends: true });
        expect(
          zeroUsage.writes[1],
          'priced-then-zero-usage sends the model again with every token count at 0',
        ).toEqual({ op: 'update', pricingInputs: 'zeroed' });
      });

      await test.step('The create really resolved a price, so there is something to destroy', async () => {
        // Asserted as an inequality against zero as well as against the
        // expected amount: a build where the price table stopped answering for
        // this model at all would leave every vector costless, and the two
        // "the cost survived" assertions would then pass having observed
        // nothing survive.
        expect(
          spanCostRepriceSpans.serverCost,
          'the model and usage the fixture sends must price above zero, or "the cost survived" ' +
            'is satisfied by a span that never had one',
        ).toBeGreaterThan(0);
      });

      await test.step('The end-of-span update left the cost and the 1.1 stamp in place', async () => {
        // The regression this spec exists for. Post-9359 the update's value
        // wins even at 0, so an update carrying NO cost must contribute no
        // value rather than a zero — and the stamp has to survive with the
        // amount, because a cost that kept its figure and lost its version
        // becomes a client cost the next write may not recompute.
        expectStored(ended, await readStored(backendClient, ended));
      });

      await test.step('A re-pricing update that resolves to nothing left it in place too', async () => {
        // The sharper case, and the one manual item 2 names: the update DOES
        // carry pricing inputs, they just price to nothing. "Re-pricing
        // resolved no cost" must not reach the row as "the cost is now 0".
        expectStored(zeroUsage, await readStored(backendClient, zeroUsage));
      });
    },
  );

  test(
    'an explicit zero clears a server-resolved cost, and clears its stamp with it',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostRepriceSpans, backendClient }) => {
      const zeroCost = vectorFor(spanCostRepriceSpans, 'priced-then-zero-cost');
      const zeroUsage = vectorFor(spanCostRepriceSpans, 'priced-then-zero-usage');

      await test.step('The pair differs only in whether the 0 is a cost or a usage (seed shape)', async () => {
        // What makes the opposite answers below a statement about the merge
        // rather than about two unrelated spans: same create, same final
        // intent ("this span is free"), expressed two ways — one of which the
        // product must honour and the other of which it must not.
        expect(zeroCost.writes[0], 'priced-then-zero-cost starts from the priced create').toEqual(
          zeroUsage.writes[0],
        );
        expect(
          zeroCost.writes[1],
          "priced-then-zero-cost's update carries total_estimated_cost: 0 and no pricing inputs",
        ).toEqual({ op: 'update', pricingInputs: 'none', cost: 0 });
      });

      await test.step('The sibling that priced to nothing kept its cost (the control)', async () => {
        // Asserted FIRST, deliberately. A build that honoured neither zero
        // would leave both spans at $6 and the assertion below would be the
        // only failure; a build that honoured both would clear both and this
        // one would be. Reading them in this order means the failure names
        // which of the two rules broke.
        expectStored(zeroUsage, await readStored(backendClient, zeroUsage));
      });

      await test.step('The deliberate zero took the cost and the version with it', async () => {
        // The free-tier branch opik#9359 added, and the reason the merge was
        // changed at all. Both halves matter: the amount says a client 0 beats
        // a server price, and the blank version says the span is now marked
        // client-priced — which is what stops the next write from re-pricing
        // it straight back to $6.
        expectStored(zeroCost, await readStored(backendClient, zeroCost));
      });
    },
  );

  test(
    'a client cost is never restamped as Opik-priced by an update that could have priced it',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostRepriceSpans, backendClient }) => {
      const client = vectorFor(spanCostRepriceSpans, 'client-cost-then-reprice');
      const serverPriced = vectorFor(spanCostRepriceSpans, 'priced-then-end');

      await test.step('The client amount and the table price are different numbers', async () => {
        // The discriminator. If the client had sent what the table resolves,
        // "the client's cost won" and "the server re-priced it" would be the
        // same observation, and only the version could tell them apart.
        expect(
          spanCostRepriceSpans.clientCost,
          'the cost the client sends must differ from what the table prices this model at',
        ).not.toBeCloseTo(spanCostRepriceSpans.serverCost, 9);
      });

      await test.step('Its update carried the full pricing inputs (seed shape)', async () => {
        // Without this the test would be "a cost nothing tried to overwrite
        // was not overwritten". The update re-sends the model and the real
        // usage, so the server had everything it needed to resolve $6 and
        // stamp it — and must not.
        expect(
          client.writes,
          'client-cost-then-reprice is a create carrying the client cost beside the model and ' +
            'usage, then a PATCH re-sending the model and usage',
        ).toEqual([
          { op: 'create', pricingInputs: 'real', cost: spanCostRepriceSpans.clientCost },
          { op: 'update', pricingInputs: 'real' },
        ]);
      });

      await test.step('The sibling with no client cost is stamped plain 1.1 (the control)', async () => {
        // Proves the pricing path still runs on this build and on this model,
        // so "the client's cost was not restamped" cannot be explained by a
        // server that priced nothing at all. The version is the bare string,
        // so a `;o<n>`/`;b<fingerprint>`/`;fb` suffix — the organization price
        // layer having been reached on an install where
        // TOGGLE_MODEL_PRICES_ENABLED is off — fails here.
        expectStored(serverPriced, await readStored(backendClient, serverPriced));
      });

      await test.step("The client's cost survived with a blank version", async () => {
        expectStored(client, await readStored(backendClient, client));
      });
    },
  );

  test(
    'the Logs Spans cost column and the trace panel report what the updates left stored',
    { tag: ['@cap:traces.update-span-api'] },
    async ({ spanCostRepriceSpans, project, backendClient, page }) => {
      const logs = new LogsPage(page);

      await test.step('The server really stored the four answers before the page is read for them', async () => {
        // A UI assertion over a seed that never merged as expected is a test
        // that cannot fail: the amounts would simply never appear, and any
        // wait for them would be indistinguishable from a rendering bug. Every
        // vector is pinned at the API first, so a failure here names the write
        // path and a failure below names the page.
        for (const vector of spanCostRepriceSpans.vectors) {
          expectStored(vector, await readStored(backendClient, vector));
        }
      });

      const traceCost = await test.step(
        'The trace rolls the stored costs up to the total the panel must show',
        async () => {
          // The aggregate the panel renders, read at the API first for the same
          // reason. Pre-9359 this figure was different and still perfectly
          // ordinary-looking, which is why the number is asserted rather than
          // its presence.
          const cost = await backendClient.getTraceCost(spanCostRepriceSpans.traceId);
          expect(cost, 'the trace must report a rolled-up cost').not.toBeNull();
          expect(
            cost!,
            `$${spanCostRepriceSpans.serverCost} x 2 kept + $${spanCostRepriceSpans.clientCost} ` +
              "client, with nothing from the span whose cost an explicit 0 cleared",
          ).toBeCloseTo(spanCostRepriceSpans.expectedTotalCost, 9);
          return cost!;
        },
      );

      const priced = spanCostRepriceSpans.vectors.filter((v) => v.expectedCost !== null);
      const cleared = spanCostRepriceSpans.vectors.filter((v) => v.expectedCost === null);

      await test.step('The stored amounts render as two distinct strings (and one renders none)', async () => {
        // What makes the per-row assertions below discriminating: a column
        // wired to one row's value, or to a constant, cannot satisfy two
        // different cells. Two and not three, deliberately — the pair that
        // kept its server price is meant to render the SAME amount, which is
        // what "neither kind of update destroyed it" looks like at the surface.
        expect(priced, 'three of the four vectors carry a cost').toHaveLength(3);
        expect(cleared, 'one of the four carries none').toHaveLength(1);
        const rendered = priced.map((v) => displayedCost(v.expectedCost!));
        expect(
          new Set(rendered).size,
          `the priced vectors must render as two distinct strings, got ${JSON.stringify(rendered)}`,
        ).toBe(2);
      });

      await test.step('Open Logs in its Spans view over the window the spans were written in', async () => {
        await logs.gotoSpans(project.id, {
          timeRange: spanCostRepriceSpans.timeRangePreset,
          size: 100,
        });
        // Gates on the count card rather than on the table: the cards are a
        // separate query from the rows, and reading a row before this one
        // resolves would compare against a placeholder.
        await expect(
          logs.metricsCardValue('count'),
          'the Spans count card resolves to the four seeded spans',
        ).toHaveText(String(spanCostRepriceSpans.vectors.length), { timeout: 60_000 });
      });

      await test.step('The table renders exactly the four seeded spans', async () => {
        // Addressed by id below, so the rows have to be the seeded ones: a
        // cell lookup against a table that had dropped a row, or listed a span
        // from elsewhere in the project, would otherwise pass on what it found.
        const rendered = await logs.readRowIdsOnPage();
        expect(
          [...rendered].sort(),
          'the Spans table lists the seeded spans and nothing else',
        ).toEqual(spanCostRepriceSpans.vectors.map((v) => v.id).sort());
      });

      await test.step('Each row names the amount its update left stored', async () => {
        for (const vector of priced) {
          const cell = logs.spanEstimatedCostCell(vector.id);
          await expect(
            cell,
            `exactly one Estimated cost cell for the '${vector.key}' span`,
          ).toHaveCount(1);
          // Matched as the node whose OWN text is the amount, exactly, rather
          // than as the cell's text content: where the Ollie assistant bridge
          // is up the cell also holds a hover "Explain" trigger, so a
          // whole-cell match reads "$6Explain" and fails for a reason that has
          // nothing to do with the cost. Exact also keeps `$6` from passing
          // for `$6.25`.
          await expect(
            cell.getByText(displayedCost(vector.expectedCost!), { exact: true }),
            `the '${vector.key}' row names ${displayedCost(vector.expectedCost!)} exactly once — ` +
              vector.workings,
          ).toHaveCount(1);
        }
      });

      await test.step('The row whose cost was cleared names no amount at all', async () => {
        for (const vector of cleared) {
          const cell = logs.spanEstimatedCostCell(vector.id);
          await expect(
            cell,
            `exactly one Estimated cost cell for the '${vector.key}' span`,
          ).toHaveCount(1);
          // Asserted as the absence of an AMOUNT rather than as a literal "-":
          // `formatCost` happens to render its `noValue` dash, but a dash is a
          // default that could reasonably become an em dash or a blank. The
          // step above is what makes this discriminating — the same column
          // rendered two amounts a moment ago, so "no amount" cannot be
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

      await test.step("The trace panel's roll-up agrees with the API", async () => {
        // The figure a user actually reads before deciding what a trace cost,
        // and a different render from the table column — `TraceStatsDisplay`
        // over the trace's own aggregate rather than one row's field. Asserted
        // against the amount the API was just shown to report, so a panel
        // summing a cost the merge should have cleared fails.
        const panel = await logs.openTraceById(spanCostRepriceSpans.traceId);
        await panel.waitForFullyLoaded();
        await expect(
          panel.estimatedCost(displayedCost(traceCost)),
          `the trace panel names ${displayedCost(traceCost)} — the rolled-up cost of the four ` +
            'spans, which is what the API answers for this trace',
        ).toHaveCount(1);
      });
    },
  );
});
