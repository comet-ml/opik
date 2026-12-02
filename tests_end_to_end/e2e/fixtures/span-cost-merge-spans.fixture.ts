import { test as baseTest } from './openrouter-region-models.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { BackendClient } from '../core/backend';

/**
 * One write in a span's life, as the merge sees it.
 *
 * `update` is `PATCH /v1/private/spans/{id}` carrying a client-set
 * `total_estimated_cost` and nothing else; `create` is `POST /v1/private/spans`
 * for the same id, either bare or with the `model`/`provider`/`usage` that let
 * the server price it. Those two requests, in either order, are the whole
 * subject: which one owns the stored cost is decided by `SpanDAO`'s `INSERT`
 * (create-last) or `PARTIAL_INSERT` (update-last) merge.
 */
export type SpanCostMergeWrite =
  | { op: 'update'; cost: number }
  | { op: 'create'; priced: boolean };

export interface SpanCostMergeVector {
  /** Stable, namespace-free handle a spec looks a vector up by. */
  key: string;
  /** The namespaced span name, as it is written and as the page renders it. */
  name: string;
  /** The span id, minted here because every write has to name the same one. */
  id: string;
  /** The writes this vector was built by, in the order they were sent. */
  writes: readonly SpanCostMergeWrite[];
  /**
   * The cost the server must have stored, or `null` for "no cost at all".
   *
   * `null` rather than 0 because that is how the API answers it: a stored 0
   * with a blank version is mapped to an absent cost by `SpanJsonRowMapper`,
   * and the page renders no amount for it.
   */
  expectedCost: number | null;
  /**
   * `total_estimated_cost_version`, or `null` for the blank version the API
   * answers by omitting the key.
   *
   * Blank is the contract for a cost the CLIENT set — `isManualCost` is exactly
   * "a cost with a blank version" — and `1.1` for one Opik priced itself.
   */
  expectedCostVersion: string | null;
  /** Why `expectedCost`/`expectedCostVersion` are what they are. */
  workings: string;
}

export interface SpanCostMergeSpansRef {
  traceId: string;
  vectors: SpanCostMergeVector[];
  /** The model both priced vectors log, identically. */
  model: string;
  /** The provider both priced vectors log, identically. */
  provider: string;
  /** The usage map both priced vectors log, identically. */
  usage: Record<string, number>;
  /** The cost a client sends on an update and that must survive a create. */
  clientCost: number;
  /** What the shipped price table bills `model` at `usage`. */
  builtInCost: number;
  /** The cost an update sets and no later write clears. */
  keptCost: number;
  /** The stamp a server-priced span carries while custom model prices are off. */
  builtInCostVersion: string;
  /** Sum of every stored cost: the trace roll-up and the Total cost KPI. */
  expectedTotalCost: number;
  /** The Logs date-range preset the expected KPI total is read under. */
  timeRangePreset: string;
}

export interface SpanCostMergeSpansFixtures {
  spanCostMergeSpans: SpanCostMergeSpansRef;
}

/** `gpt-4o-mini`, logged as `openai` — the provider its price row is keyed under. */
const MODEL = 'gpt-4o-mini';
const PROVIDER = 'openai';

/**
 * 1M prompt + 1M completion tokens.
 *
 * Round millions so the arithmetic below is readable, and large enough that the
 * resolved amount clears `formatCost`'s `<$0.01` floor by two orders of
 * magnitude — the UI half reads an exact dollar string, and a price under a
 * cent renders as the floor marker instead.
 */
const PROMPT_TOKENS = 1_000_000;
const COMPLETION_TOKENS = 1_000_000;

/**
 * What the server must resolve for `MODEL` at that usage:
 * 1M x $1.5e-07 in + 1M x $6e-07 out.
 *
 * The one number here a price-file refresh can move. If `gpt-4o-mini` is
 * re-priced, this and `EXPECTED_TOTAL_COST` move together and both the API and
 * the UI assertions naming them fail with the arithmetic in the message — the
 * failure mode `span-cost-resolution.spec.ts` hit when
 * `mistral/voxtral-mini-tts-latest` moved under a hand-computed expectation.
 * `CLIENT_COST` and `KEPT_COST` cannot move: the client sends those.
 */
const BUILT_IN_COST = 0.75;

/**
 * The stamp a server-priced span carries, asserted with no suffix.
 *
 * `CostVersion.of` appends `;o<n>`, `;b<fingerprint>` or `;fb` once prices have
 * actually been looked up in an organization's own rows — and with
 * `TOGGLE_MODEL_PRICES_ENABLED` off (the default, and what an OSS install runs)
 * `layersFor()` short-circuits to `BUILT_IN_ONLY` and the stamp stays plain.
 * Asserting the bare string is what pins that: a suffix appearing here would
 * mean the organization price layer had been reached on an install where it is
 * disabled.
 */
const BUILT_IN_COST_VERSION = '1.1';

/** The cost a client asserts on the update of `client-cost`. */
const CLIENT_COST = 0.5;

/**
 * The cost the `five-*` vectors are set to and that nothing afterwards clears.
 *
 * Deliberately far from `BUILT_IN_COST` and from `CLIENT_COST`, and a whole
 * number, so each of the four rendered cells in the UI half is a visibly
 * different string.
 */
const KEPT_COST = 5;

/**
 * The six vectors, as six write programs over one trace.
 *
 * Three pairs, and each pair is a controlled comparison rather than a single
 * assertion:
 *
 * 1. `zero-before-create` / `five-before-create` — the headline change
 *    (opik#9359). Identical write programs except for ONE extra
 *    `PATCH total_estimated_cost: 0`. Pre-9359 `PARTIAL_INSERT` resolved the
 *    cost with `multiIf(new > 0, new, old > 0, old, new)`, so a 0 arriving on
 *    an update was discarded and the span kept the $5 already stored — the page
 *    went on showing the previous amount for a cost its producer had zeroed.
 *    The `five-` vector is what makes the `zero-` one a finding: it proves the
 *    seed CAN store a cost through this path, so "no cost" cannot be explained
 *    by the `PATCH` never having landed.
 *
 * 2. `zero-after-create` / `five-after-create` — the same pair with the create
 *    first, so the writes go down `UPDATE` instead of `PARTIAL_INSERT`. That
 *    path already honoured a 0 before this PR, which is exactly why it is worth
 *    pinning: the point of the change is that the two write orders now AGREE,
 *    and a fix that moved the asymmetry rather than removing it would satisfy
 *    pair 1 alone.
 *
 * 3. `client-cost` / `built-in` — the second default-on change. Both log the
 *    same model and the same usage, so the server could price either; they
 *    differ only in that `client-cost` had a cost of its own before its create
 *    arrived. Pre-9359 `INSERT` took the version from whichever side it liked
 *    (`LENGTH(old.version) > 0 ? old : new`), so the client's cost was stored
 *    under the create's `1.1` stamp — labelled as Opik-priced. Nothing on the
 *    page shows that label, and `isManualCost` reads exactly it to decide
 *    whether a later update may recompute the cost, so the wrong label
 *    mis-prices the span on a subsequent write rather than on this one.
 *
 * Every expected amount is therefore either a number the client sent (which the
 * server may not alter) or the shipped table's own answer for `MODEL`.
 */
const VECTORS: ReadonlyArray<Omit<SpanCostMergeVector, 'name' | 'id'>> = [
  {
    key: 'zero-before-create',
    writes: [
      { op: 'update', cost: KEPT_COST },
      { op: 'update', cost: 0 },
      { op: 'create', priced: false },
    ],
    expectedCost: null,
    expectedCostVersion: null,
    workings:
      `PATCH ${KEPT_COST} then PATCH 0 before the span exists, then a bare POST: the 0 is the ` +
      'last cost any write set, so the span must carry none at all. Pre-9359 the 0 was ' +
      `discarded and the span kept ${KEPT_COST}`,
  },
  {
    key: 'five-before-create',
    writes: [
      { op: 'update', cost: KEPT_COST },
      { op: 'create', priced: false },
    ],
    expectedCost: KEPT_COST,
    expectedCostVersion: null,
    workings:
      `PATCH ${KEPT_COST} before the span exists, then a bare POST that can price nothing: the ` +
      'client cost survives the create, with the blank version that marks it as the client\'s',
  },
  {
    key: 'zero-after-create',
    writes: [
      { op: 'create', priced: false },
      { op: 'update', cost: KEPT_COST },
      { op: 'update', cost: 0 },
    ],
    expectedCost: null,
    expectedCostVersion: null,
    workings:
      `a bare POST, then PATCH ${KEPT_COST} then PATCH 0 down the UPDATE path: must agree with ` +
      'zero-before-create, which is what "either side of the create" means',
  },
  {
    key: 'five-after-create',
    writes: [
      { op: 'create', priced: false },
      { op: 'update', cost: KEPT_COST },
    ],
    expectedCost: KEPT_COST,
    expectedCostVersion: null,
    workings:
      `a bare POST then PATCH ${KEPT_COST} down the UPDATE path: must agree with ` +
      'five-before-create',
  },
  {
    key: 'client-cost',
    writes: [
      { op: 'update', cost: CLIENT_COST },
      { op: 'create', priced: true },
    ],
    expectedCost: CLIENT_COST,
    expectedCostVersion: null,
    workings:
      `PATCH ${CLIENT_COST} before the span exists, then a POST carrying ${MODEL} and the usage ` +
      `the table prices at $${BUILT_IN_COST}: the client's cost wins AND keeps a blank version, ` +
      'so a later update is still allowed to leave it alone',
  },
  {
    key: 'built-in',
    writes: [{ op: 'create', priced: true }],
    expectedCost: BUILT_IN_COST,
    expectedCostVersion: BUILT_IN_COST_VERSION,
    workings:
      `one POST carrying ${MODEL} and the same usage, and no cost: the server prices it at ` +
      `1M x $1.5e-07 in + 1M x $6e-07 out = $${BUILT_IN_COST} and stamps it ` +
      `'${BUILT_IN_COST_VERSION}' — the sibling of client-cost in every respect but write order`,
  },
];

/**
 * The sum of every stored cost: $5 + $5 + $0.5 + $0.75.
 *
 * The number the Logs *Total cost* card and the trace's roll-up must report.
 * Pre-9359 both read $5 higher, because `zero-before-create` kept the $5 its
 * zeroing update was supposed to clear — an aggregate that still looks like a
 * perfectly ordinary figure, which is why it is worth asserting.
 */
const EXPECTED_TOTAL_COST = KEPT_COST * 2 + CLIENT_COST + BUILT_IN_COST;

/** The Logs preset the KPI total is read under; every span is written at `now`. */
const TIME_RANGE_PRESET = 'past7days';

/** How long a span is given to become readable by id after its first write. */
const READABLE_TIMEOUT_MS = 60_000;
const READABLE_POLL_MS = 250;

/** How long one update's own cost is given to become visible. See `settleUpdatedCost`. */
const SETTLE_TIMEOUT_MS = 20_000;
const SETTLE_POLL_MS = 250;

/**
 * Block until a span's row exists, after the FIRST write of its program.
 *
 * Only existence, and only once: the writes after this one have to be sent
 * exactly as a client sends them, because the order and the adjacency of the
 * requests are the subject. A gate that waited for each write's expected COST
 * would encode the merge's answer into the seed, so a build that got the merge
 * wrong would fail here — as a seeding timeout — instead of at the assertion
 * that names the defect.
 *
 * An update to an id that does not exist yet writes a partial row which
 * `GET /v1/private/spans/{id}` answers 200 for, so this is the same check for
 * both write orders.
 */
async function waitForSpanRow(
  backendClient: BackendClient,
  vector: { key: string; id: string },
): Promise<void> {
  const start = Date.now();
  while (Date.now() - start < READABLE_TIMEOUT_MS) {
    if ((await backendClient.getSpanPayload(vector.id)) !== null) return;
    await new Promise((r) => setTimeout(r, READABLE_POLL_MS));
  }
  throw new Error(
    `[spanCostMergeSpans fixture] the '${vector.key}' span ${vector.id} never became readable ` +
      `by id after its first write (${Date.now() - start}ms). Nothing about the cost merge has ` +
      'been observed yet — this is ingestion, not a pricing answer.',
  );
}

/**
 * Give one UPDATE's own cost time to become visible before the next write goes
 * out — BEST EFFORT, and deliberately so.
 *
 * QA on 2.4.4 staging. The merge the `INSERT` path performs reads the stored
 * row (`old_span.total_estimated_cost > 0 ? old : new`), so a create that runs
 * before the preceding PATCH is visible merges against the PATCH BEFORE it —
 * and `zero-before-create` came back holding the $5 its zeroing update had
 * cleared, permanently, on a build whose SQL is right. Under two workers on a
 * shared cloud workspace that happened often enough to red the file; serially
 * it never did.
 *
 * What keeps this from encoding the answer into the seed is that it never
 * fails. On a build that honours the 0 it settles in a beat and the writes go
 * out ordered; on a build that discards it — the pre-9359 defect this vector
 * exists to catch — the poll simply runs out and the fixture carries on, so the
 * test still fails at `expectStored` with the sentence that names the defect
 * rather than here as a seeding timeout. Which is exactly the trade-off
 * `waitForSpanRow` above refuses to make with a HARD gate.
 *
 * `null` is the expected observable for a cost of 0: `SpanJsonRowMapper` maps a
 * stored 0 under a blank version to an absent cost.
 */
async function settleUpdatedCost(
  backendClient: BackendClient,
  spanId: string,
  expected: number | null,
): Promise<void> {
  const deadline = Date.now() + SETTLE_TIMEOUT_MS;
  for (;;) {
    const payload = await backendClient.getSpanPayload(spanId);
    if (payload !== null && payload.totalEstimatedCost === expected) return;
    if (Date.now() > deadline) return;
    await new Promise((r) => setTimeout(r, SETTLE_POLL_MS));
  }
}

/**
 * One trace carrying six spans, each built by a different sequence of
 * `PATCH /v1/private/spans/{id}` and `POST /v1/private/spans` writes.
 *
 * Written over the REST client rather than through the bridge for two reasons.
 * The Python SDK will not send a `total_estimated_cost` at all, so the merge is
 * unreachable through it; and the bridge's `/traces` route emits through
 * `@opik.track`, which would add a root span carrying no model and no usage —
 * harmless to the costs, but it breaks the "the project holds exactly these six
 * spans" read that both halves of the spec rest on.
 *
 * Every write's status is checked here. A `PATCH` answers 204 and a `POST` 201,
 * and a seed that silently got a 4xx on one of several writes is the one input
 * that could make a merge assertion pass for the wrong reason.
 *
 * Teardown deletes the trace, and with it its spans, from a `finally` that opens
 * the moment the id exists: every write runs BEFORE `use()`, and the trace's own
 * rolled-up cost is one of the things asserted, so a failure must not leave
 * priced spans behind.
 */
export const test = baseTest.extend<SpanCostMergeSpansFixtures>({
  spanCostMergeSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const vectors: SpanCostMergeVector[] = VECTORS.map((vector) => ({
      ...vector,
      name: `${testNamespace}-${vector.key}`,
      id: uuid7(),
    }));

    const traceId = uuid7();
    const now = new Date();
    const usage = {
      prompt_tokens: PROMPT_TOKENS,
      completion_tokens: COMPLETION_TOKENS,
      total_tokens: PROMPT_TOKENS + COMPLETION_TOKENS,
    };

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-span-cost-merge-trace`,
        source: 'sdk',
        input: { question: 'seeded span cost merge' },
        output: { answer: 'seeded span cost merge' },
        startTime: now,
        endTime: now,
      });

      for (const vector of vectors) {
        for (const [index, write] of vector.writes.entries()) {
          if (write.op === 'update') {
            const { status, message } = await backendClient.updateSpan({
              spanId: vector.id,
              projectName: project.name,
              traceId,
              totalEstimatedCost: write.cost,
            });
            if (status !== 204) {
              throw new Error(
                `[spanCostMergeSpans fixture] PATCH ${index + 1} of '${vector.key}' ` +
                  `(cost ${write.cost}) answered ${status}: ${message}`,
              );
            }
            // Best effort, and never before the first write — that one is
            // gated on existence below, which is what makes the row readable
            // at all. See `settleUpdatedCost`.
            if (index > 0) {
              await settleUpdatedCost(backendClient, vector.id, write.cost > 0 ? write.cost : null);
            }
          } else {
            // `createSpan` throws on anything but 201 itself.
            await backendClient.createSpan({
              id: vector.id,
              traceId,
              projectName: project.name,
              name: vector.name,
              source: 'sdk',
              type: 'llm',
              startTime: now,
              endTime: now,
              // Priced vectors carry what the server needs to price them and no
              // cost of their own; bare ones carry neither, so the only cost
              // they can hold is one an update set.
              ...(write.priced ? { model: MODEL, provider: PROVIDER, usage } : {}),
            });
          }
          if (index === 0) await waitForSpanRow(backendClient, vector);
        }
      }

      const ref: SpanCostMergeSpansRef = {
        traceId,
        vectors,
        model: MODEL,
        provider: PROVIDER,
        usage,
        clientCost: CLIENT_COST,
        builtInCost: BUILT_IN_COST,
        keptCost: KEPT_COST,
        builtInCostVersion: BUILT_IN_COST_VERSION,
        expectedTotalCost: EXPECTED_TOTAL_COST,
        timeRangePreset: TIME_RANGE_PRESET,
      };

      await testInfo.attach('opik.spanCostMergeSpans', {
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
          console.warn(`[spanCostMergeSpans fixture] delete warning for trace ${traceId}:`, err);
        }
      }
    }
  },
});

export { expect } from './openrouter-region-models.fixture';
