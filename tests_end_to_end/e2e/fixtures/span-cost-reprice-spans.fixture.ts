import { test as baseTest } from './otlp-environment-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { BackendClient } from '../core/backend';

/**
 * What one write of a vector's program carries.
 *
 * Spelled as DATA rather than as a sequence of calls so the spec can assert the
 * seed's own shape before it asserts anything about the product: two vectors
 * that are meant to differ in exactly one field are checkable here, and a seed
 * that drifted into comparing two unrelated spans fails as a seed-shape
 * assertion instead of as a confusing cost mismatch.
 */
export interface SpanRepriceWrite {
  /** `POST /v1/private/spans` or `PATCH /v1/private/spans/{id}`. */
  op: 'create' | 'update';
  /**
   * The `model`/`provider`/`usage` trio this write carries — the inputs
   * server-side pricing resolves a cost FROM.
   *
   *  - `none` — none of the three. For a create, a span the server cannot
   *    price; for an update, the ordinary end-of-span PATCH.
   *  - `real` — the model and the token counts the shipped price table answers
   *    {@link SERVER_COST} for.
   *  - `zeroed` — the same model, every token count 0. The shape that makes
   *    re-pricing resolve to nothing, which is the case manual verification
   *    item 2 of 2.4.4 asks about: a stored cost must survive it.
   */
  pricingInputs: 'none' | 'real' | 'zeroed';
  /**
   * `total_estimated_cost` on this write, or absent when the write sends none.
   *
   * Optional rather than nullable, and `0` is a value a write states: the
   * deliberate free-tier branch opik#9359 added is exactly "the client sent 0",
   * and a field that treated 0 as absent could not express it.
   */
  cost?: number;
  /**
   * `output` and `end_time` — what makes a write the update a real producer
   * sends when a call finishes.
   *
   * Its own flag rather than folded into `pricingInputs: 'none'`, because the
   * two are different claims about the same PATCH: one is "this update carries
   * no pricing inputs", the other is "this update is the one every SDK sends".
   */
  ends?: boolean;
}

/** One span, the program of writes that built it, and what it must have stored. */
export interface SpanRepriceVector {
  /** Stable handle a test names a vector by, independent of the namespaced name. */
  key: string;
  /** The namespaced span name, as it is written and as the page renders it. */
  name: string;
  /** The span id, minted here because every write has to name the same one. */
  id: string;
  /** The writes this vector was built by, in the order they were sent. */
  writes: readonly SpanRepriceWrite[];
  /**
   * The cost the server must have stored, or `null` for "no cost at all".
   *
   * `null` rather than 0 because that is how the API answers it: a stored 0
   * under a blank version is mapped to an absent cost by `SpanJsonRowMapper`,
   * and the page renders no amount for it.
   */
  expectedCost: number | null;
  /**
   * `total_estimated_cost_version`, or `null` for the BLANK version the API
   * spells by omitting the key.
   *
   * The half that decides later behaviour rather than display: `isManualCost`
   * is exactly "a cost with a blank version", so this is what says whether the
   * NEXT write may recompute the amount. A client cost restamped `1.1` reads
   * as a perfectly ordinary number today and is re-priced tomorrow.
   */
  expectedCostVersion: string | null;
  /** Why that is the answer, in one sentence, for the failure message. */
  workings: string;
}

export interface SpanCostRepriceSpansRef {
  /** The trace every vector's span hangs off, so the set is readable as one. */
  traceId: string;
  vectors: SpanRepriceVector[];
  model: string;
  provider: string;
  /** The `usage` map the `real` writes send. */
  usage: Record<string, number>;
  /** The `usage` map the `zeroed` writes send — the same keys, all at 0. */
  zeroedUsage: Record<string, number>;
  /** What the shipped price table resolves `usage` on `model` to. */
  serverCost: number;
  /** The stamp a server-resolved cost carries with the price toggle off. */
  serverCostVersion: string;
  /** The cost the client sends on the one vector that sends one. */
  clientCost: number;
  /** The trace's rolled-up total: the sum of every stored cost. */
  expectedTotalCost: number;
  /** The Logs preset the rows are read under; every span is written at `now`. */
  timeRangePreset: string;
}

export interface SpanCostRepriceSpansFixtures {
  spanCostRepriceSpans: SpanCostRepriceSpansRef;
}

/**
 * The model the priced writes name, spelled exactly as the shipped price table
 * keys it.
 *
 * `claude-haiku-4-5-20251001`, not the dotted `claude-haiku-4.5-20251001` a
 * provider's own docs use: `model_prices_and_context_window.json` keys the
 * Anthropic row with hyphens, and a spec whose subject is an amount must not
 * also be testing whether model-name normalisation happens to find it.
 */
const MODEL = 'claude-haiku-4-5-20251001';
const PROVIDER = 'anthropic';

/**
 * One million in and one million out, so the resolved cost is a round number
 * and a wrong one is obvious on the page.
 *
 * $1/M in + $5/M out = $6.00 exactly. Chosen over the $0.75 the sibling
 * `span-cost-merge-spans` fixture uses because the amounts here must be
 * distinguishable from the client cost at the Logs column's two-decimal
 * formatting, and because $6 is the figure the 2.4.4 exploration verified.
 */
const PROMPT_TOKENS = 1_000_000;
const COMPLETION_TOKENS = 1_000_000;

/** 1M x $1e-06 in + 1M x $5e-06 out. */
const SERVER_COST = 6;

/**
 * The version a server-resolved cost is stamped with while
 * `TOGGLE_MODEL_PRICES_ENABLED` is off, which is its default.
 *
 * The bare string, with no `;o<n>`/`;b<fingerprint>`/`;fb` suffix: those are
 * the organization-price layer's stamps, and seeing one here would mean the
 * layer had been reached on an install where the toggle is off.
 */
const SERVER_COST_VERSION = '1.1';

/**
 * The cost the client sends on `client-cost-then-reprice`, deliberately unlike
 * {@link SERVER_COST}.
 *
 * If the two agreed, "the client's cost survived the re-pricing update" and
 * "the server re-priced it" would be the same observation.
 */
const CLIENT_COST = 0.5;

/**
 * The four vectors, each a span and the program that built it.
 *
 * All four start from the SAME create — one `POST` carrying {@link MODEL} and
 * the real usage — so the create is a constant and the second write is the
 * single variable. That is what makes the set a claim about what an UPDATE does
 * to a cost the server already resolved, rather than four unrelated spans.
 *
 * `client-cost-then-reprice` is the one exception, and it says so: its create
 * carries a cost of its own as well, because "a client cost is never restamped"
 * needs a client cost to exist before the update arrives.
 *
 * Deliberately NOT the vectors `span-cost-merge-spans` already seeds. Every
 * update there carries an explicit `total_estimated_cost`, which is the half of
 * opik#9359 that spec covers; every update here carries pricing INPUTS or
 * nothing at all, which is the half nothing reached — and the half the release
 * report's manual item 2 is about.
 */
const VECTORS: ReadonlyArray<Omit<SpanRepriceVector, 'name' | 'id'>> = [
  {
    key: 'priced-then-end',
    writes: [
      { op: 'create', pricingInputs: 'real' },
      { op: 'update', pricingInputs: 'none', ends: true },
    ],
    expectedCost: SERVER_COST,
    expectedCostVersion: SERVER_COST_VERSION,
    workings:
      `a POST carrying ${MODEL} and the usage the table prices at $${SERVER_COST}, then the ` +
      'ordinary end-of-span PATCH — an output and an end_time, no cost and no usage: the ' +
      'resolved cost and its 1.1 stamp must both survive a write that said nothing about them',
  },
  {
    key: 'priced-then-zero-usage',
    writes: [
      { op: 'create', pricingInputs: 'real' },
      { op: 'update', pricingInputs: 'zeroed' },
    ],
    expectedCost: SERVER_COST,
    expectedCostVersion: SERVER_COST_VERSION,
    workings:
      'the same priced POST, then a PATCH re-sending the model with every token count at 0, so ' +
      `re-pricing resolves to nothing: a price that could not be resolved must not wipe the ` +
      `$${SERVER_COST} already stored`,
  },
  {
    key: 'priced-then-zero-cost',
    writes: [
      { op: 'create', pricingInputs: 'real' },
      { op: 'update', pricingInputs: 'none', cost: 0 },
    ],
    expectedCost: null,
    expectedCostVersion: null,
    workings:
      'the same priced POST, then a PATCH whose total_estimated_cost is an explicit 0 — the ' +
      'deliberate free-tier branch opik#9359 added: the client overrides the server price, so ' +
      'the span ends up with no cost and no Opik stamp at all',
  },
  {
    key: 'client-cost-then-reprice',
    writes: [
      { op: 'create', pricingInputs: 'real', cost: CLIENT_COST },
      { op: 'update', pricingInputs: 'real' },
    ],
    expectedCost: CLIENT_COST,
    expectedCostVersion: null,
    workings:
      `a POST carrying $${CLIENT_COST} of the client's own ALONGSIDE ${MODEL} and the usage the ` +
      `table prices at $${SERVER_COST}, then a PATCH re-sending both: the client's amount wins ` +
      'and keeps its blank version, so a later update is still allowed to leave it alone',
  },
];

/** The Logs preset the rows are read under; every span is written at `now`. */
const TIME_RANGE_PRESET = 'past7days';

/** How long a span is given to become readable by id after its first write. */
const READABLE_TIMEOUT_MS = 60_000;
const READABLE_POLL_MS = 250;

/**
 * Block until a span's row exists, after the FIRST write of its program.
 *
 * Existence only, and only once. The writes after this one go out exactly as a
 * producer sends them, because their adjacency is the subject; and a gate that
 * waited for each write's expected COST would encode the merge's answer into
 * the seed, so a build that got it wrong would fail here as a seeding timeout
 * instead of at the assertion that names the defect.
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
    `[spanCostRepriceSpans fixture] the '${vector.key}' span ${vector.id} never became readable ` +
      `by id after its first write (${Date.now() - start}ms). Nothing about the cost merge has ` +
      'been observed yet — this is ingestion, not a pricing answer.',
  );
}

/**
 * One trace carrying four spans, each a server-priced span followed by a
 * different kind of update.
 *
 * Written over the REST client rather than the bridge, for the two reasons
 * `span-cost-merge-spans` gives: the Python SDK will not send a
 * `total_estimated_cost` at all, and the bridge's `/traces` route emits through
 * `@opik.track`, which would add a root span carrying no model and no usage and
 * break the "the trace holds exactly these four spans" read both halves of the
 * spec rest on.
 *
 * Every write's status is checked here — a `PATCH` answers 204 and a `POST` 201
 * — because a seed that silently took a 4xx on the second of two writes is the
 * one input that could make a cost assertion pass for the wrong reason.
 *
 * Teardown deletes the trace, and with it its spans, from a `finally` that opens
 * the moment the id exists: every write runs BEFORE `use()`, and the trace's own
 * rolled-up cost is one of the things asserted, so a failure must not leave
 * priced spans behind.
 */
export const test = baseTest.extend<SpanCostRepriceSpansFixtures>({
  spanCostRepriceSpans: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const vectors: SpanRepriceVector[] = VECTORS.map((vector) => ({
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
    const zeroedUsage = { prompt_tokens: 0, completion_tokens: 0, total_tokens: 0 };
    const pricingFor = (
      inputs: SpanRepriceWrite['pricingInputs'],
    ): { model?: string; provider?: string; usage?: Record<string, number> } => {
      if (inputs === 'none') return {};
      return { model: MODEL, provider: PROVIDER, usage: inputs === 'real' ? usage : zeroedUsage };
    };

    try {
      await backendClient.createTraceWithSource({
        id: traceId,
        projectName: project.name,
        name: `${testNamespace}-span-cost-reprice-trace`,
        source: 'sdk',
        input: { question: 'seeded span cost reprice' },
        output: { answer: 'seeded span cost reprice' },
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
              ...pricingFor(write.pricingInputs),
              ...(write.ends ? { output: { answer: 'ended' }, endTime: now } : {}),
              ...(write.cost === undefined ? {} : { totalEstimatedCost: write.cost }),
            });
            if (status !== 204) {
              throw new Error(
                `[spanCostRepriceSpans fixture] PATCH ${index + 1} of '${vector.key}' ` +
                  `answered ${status}: ${message}`,
              );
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
              ...pricingFor(write.pricingInputs),
              ...(write.cost === undefined ? {} : { totalEstimatedCost: write.cost }),
            });
          }
          if (index === 0) await waitForSpanRow(backendClient, vector);
        }
      }

      const ref: SpanCostRepriceSpansRef = {
        traceId,
        vectors,
        model: MODEL,
        provider: PROVIDER,
        usage,
        zeroedUsage,
        serverCost: SERVER_COST,
        serverCostVersion: SERVER_COST_VERSION,
        clientCost: CLIENT_COST,
        expectedTotalCost: vectors.reduce((sum, v) => sum + (v.expectedCost ?? 0), 0),
        timeRangePreset: TIME_RANGE_PRESET,
      };

      await testInfo.attach('opik.spanCostRepriceSpans', {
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
            `[spanCostRepriceSpans fixture] delete warning for trace ${traceId}:`,
            err,
          );
        }
      }
    }
  },
});

export { expect } from './otlp-environment-spans.fixture';
