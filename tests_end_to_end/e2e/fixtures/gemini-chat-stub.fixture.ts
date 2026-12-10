import * as http from 'node:http';
import { expect } from '@playwright/test';
import { Opik } from 'opik';
import { test as baseTest } from './autocomplete-filter-traces.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';

/**
 * The model the stub reports as `modelVersion`, and the one its spans price on.
 *
 * The same model `geminiThinkingStub` uses, for the same reason: its shipped
 * price row publishes an input rate ($3e-07) and an output rate ($2.5e-06), so
 * a span that lost either counter prices visibly differently.
 */
export const GEMINI_CHAT_MODEL = 'gemini-2.5-flash';

/**
 * The counters every stubbed answer reports, streamed or not.
 *
 * Deliberately a plain three-counter map, with no `thoughtsTokenCount` and no
 * `toolUsePromptTokenCount`: the fold those two drive is
 * `ts-sdk-gemini-thinking-tokens.spec.ts`'s subject, and a spec about WHICH
 * CALLS are traced wants a usage map whose expected value is the same on every
 * one of them, so that four spans agreeing is a fact about the four calls
 * rather than about four different foldings.
 *
 * `prompt` and `completion` differ so a span that swapped them is not the same
 * number, and the total is their sum so the thinking branch in `parseUsage`
 * (which fires only when the provider's total disagrees with the naive pair)
 * stays out of this spec entirely.
 */
export const GEMINI_CHAT_USAGE = {
  promptTokenCount: 11,
  candidatesTokenCount: 7,
  totalTokenCount: 18,
} as const;

/** The whole answer a non-streamed stubbed call returns. */
export const GEMINI_CHAT_REPLY = 'stubbed chat reply';

/**
 * The streamed answer, as the three chunks it arrives in.
 *
 * Three rather than one so the aggregation is observable: the tracker has to
 * join consecutive text parts into ONE span carrying the whole answer, and a
 * build that logged a span per chunk, or kept only the first or last, lands on
 * a different string and a different span count.
 */
export const GEMINI_CHAT_STREAM_CHUNKS = ['stubbed ', 'streamed ', 'reply'] as const;

/** What {@link GEMINI_CHAT_STREAM_CHUNKS} must come back as, once aggregated. */
export const GEMINI_CHAT_STREAMED_REPLY = GEMINI_CHAT_STREAM_CHUNKS.join('');

/** The two Gemini operations this stub serves, as they appear in the URL. */
export type GeminiChatOperation = 'generateContent' | 'streamGenerateContent';

/** One request the stub served, with the body the client sent. */
export interface GeminiChatStubRequest {
  operation: GeminiChatOperation;
  /** The parsed request body — `contents` here is the chat history on the wire. */
  body: Record<string, unknown>;
}

export interface GeminiChatStubRef {
  /** The `httpOptions.baseUrl` a `GoogleGenAI` client is pointed at. */
  baseUrl: string;
  /** An Opik client configured for this run's workspace and the seeded project. */
  opikClient: Opik;
  model: string;
  usage: typeof GEMINI_CHAT_USAGE;
  reply: string;
  streamedReply: string;
  /** Every request the stub served, in arrival order. */
  served(): GeminiChatStubRequest[];
  /** How many of them took a given operation. */
  countOf(operation: GeminiChatOperation): number;
  /** Paths the stub was asked for that it does not serve, if any. */
  unexpectedRequests(): string[];
}

export interface GeminiChatStubFixtures {
  geminiChatStub: GeminiChatStubRef;
}

export const test = baseTest.extend<GeminiChatStubFixtures>({
  /**
   * A local stub Gemini endpoint serving BOTH `:generateContent` and
   * `:streamGenerateContent`, plus an Opik client, for driving `trackGemini`
   * over a chat session (opik#10226).
   *
   * Separate from `geminiThinkingStub` rather than an option on it. That
   * fixture serves `:generateContent` only and records anything else as
   * unexpected — which is load-bearing there, because its spec's claim is that
   * the call it drove took the non-streaming path. Teaching it to answer the
   * streaming path too would quietly remove that spec's negative half.
   *
   * Hermetic by construction, as every stub in this chain is: an ephemeral port
   * on 127.0.0.1, no key, no network. So the counters, the model name, the
   * answer text and therefore the resolved price are fixed by this file, and a
   * chat's history is whatever the client actually put on the wire.
   *
   * ## Why the paths are matched by suffix
   *
   * `@google/genai` builds its own URL under the base it is given —
   * `<baseUrl>/<apiVersion>/models/<model>:<operation>`, plus `?alt=sse` for the
   * streaming one — and both the version segment and the model segment are the
   * client's business. Matching the operation suffix pins what is being asked
   * for without freezing a URL shape a client upgrade is free to change.
   * Everything else is recorded as unexpected, so a call this stub was not
   * written for fails loudly rather than being answered with something plausible.
   *
   * **Teardown deletes every trace in the project**, for the reason
   * `geminiThinkingStub` documents: the tracker mints its own trace and span
   * ids, so a seed fixture cannot register them, and deleting a project does not
   * delete its traces. The project is the test's own, created under the run
   * prefix, so everything in it belongs to this test.
   */
  geminiChatStub: async ({ envConfig, project, backendClient }, use, testInfo) => {
    const served: GeminiChatStubRequest[] = [];
    const unexpected: string[] = [];

    /** One non-streamed answer, and the shape each streamed chunk is built from. */
    const answer = (parts: Array<{ text: string }>, final: boolean) => ({
      candidates: [
        {
          content: { role: 'model', parts },
          index: 0,
          // Only the last chunk carries it. `extractCuratedHistory` keeps a
          // turn only when the model content is valid, and the tracker reads the
          // finish reason into the span metadata from whichever chunk has one.
          ...(final ? { finishReason: 'STOP' } : {}),
        },
      ],
      modelVersion: GEMINI_CHAT_MODEL,
      // No `promptTokensDetails`/`candidatesTokensDetails`: the tracker strips
      // both before flattening the rest under `original_usage.`, so sending
      // them would add keys a whole-object usage comparison has to carry
      // without saying anything about this spec's subject.
      ...(final ? { usageMetadata: { ...GEMINI_CHAT_USAGE } } : {}),
    });

    const server = http.createServer((req, res) => {
      // Drained even when unused: an unread request body hangs the client's
      // socket rather than failing it, which from the spec's side looks like
      // the tracker never returning.
      let raw = '';
      req.on('data', (chunk) => {
        raw += chunk;
      });
      req.on('end', () => {
        const path = (req.url ?? '').split('?')[0];
        const operation: GeminiChatOperation | null =
          req.method === 'POST' && path.endsWith(':streamGenerateContent')
            ? 'streamGenerateContent'
            : req.method === 'POST' && path.endsWith(':generateContent')
              ? 'generateContent'
              : null;

        if (operation === null) {
          unexpected.push(`${req.method} ${path}`);
          res.writeHead(404, { 'content-type': 'application/json' });
          res.end(
            JSON.stringify({
              error: {
                message:
                  'stub serves POST *:generateContent and POST *:streamGenerateContent only',
              },
            }),
          );
          return;
        }
        // The model is answered fixed, which is what keeps the price an exact
        // number — so a client that asked for a different model would still be
        // answered `gemini-2.5-flash`. Recorded as unexpected rather than
        // answered differently, so the spec's own assertion catches it.
        if (!path.includes(`${GEMINI_CHAT_MODEL}:${operation}`)) {
          unexpected.push(`POST ${path} named a model other than ${GEMINI_CHAT_MODEL}`);
        }

        let body: Record<string, unknown> = {};
        try {
          body = raw ? (JSON.parse(raw) as Record<string, unknown>) : {};
        } catch {
          // Recorded rather than thrown: a body this stub cannot read is a fact
          // about the client, and the spec asserts on `served()`.
          unexpected.push(`POST ${path} carried a body that is not JSON`);
        }
        served.push({ operation, body });

        if (operation === 'generateContent') {
          res.writeHead(200, { 'content-type': 'application/json' });
          res.end(JSON.stringify(answer([{ text: GEMINI_CHAT_REPLY }], true)));
          return;
        }

        // Server-sent events, which is what `alt=sse` asks for and what the
        // client's stream reader splits on: one `data:` line per chunk,
        // separated by a blank line.
        res.writeHead(200, {
          'content-type': 'text/event-stream',
          'cache-control': 'no-cache',
          connection: 'keep-alive',
        });
        GEMINI_CHAT_STREAM_CHUNKS.forEach((text, i) => {
          const final = i === GEMINI_CHAT_STREAM_CHUNKS.length - 1;
          res.write(`data: ${JSON.stringify(answer([{ text }], final))}\n\n`);
        });
        res.end();
      });
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const address = server.address();
    if (address === null || typeof address === 'string') {
      server.close();
      throw new Error('geminiChatStub: the stub server reported no numeric port');
    }
    const baseUrl = `http://127.0.0.1:${address.port}`;

    // Gated on the deployment exactly as the sibling stubs gate the same
    // settings: without a key, a cloud run writes nothing and the spec's
    // ingestion poll times out instead of saying what was missing.
    if (envConfig.deployment !== 'oss') {
      expect(
        envConfig.apiKey,
        'geminiChatStub needs an API key to write traces on a ' +
          `${envConfig.deployment} deployment — global-setup mints one into OPIK_API_KEY`,
      ).toBeTruthy();
    }
    const opikClient = new Opik({
      apiKey: envConfig.apiKey ?? undefined,
      workspaceName: envConfig.workspace,
      apiUrl: envConfig.apiBaseUrl,
      projectName: project.name,
    });

    try {
      await use({
        baseUrl,
        opikClient,
        model: GEMINI_CHAT_MODEL,
        usage: GEMINI_CHAT_USAGE,
        reply: GEMINI_CHAT_REPLY,
        streamedReply: GEMINI_CHAT_STREAMED_REPLY,
        served: () => served.map((entry) => ({ ...entry })),
        countOf: (operation) => served.filter((entry) => entry.operation === operation).length,
        unexpectedRequests: () => [...unexpected],
      });
    } finally {
      await new Promise<void>((resolve) => server.close(() => resolve()));
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          const traceIds = await backendClient.listTraceIds({ projectId: project.id, size: 200 });
          if (traceIds.length > 0) await backendClient.deleteTraces(traceIds);
        } catch (err) {
          // Never rethrow from teardown: a cleanup failure must not replace the
          // test's own error.
          console.warn('[geminiChatStub fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './autocomplete-filter-traces.fixture';
