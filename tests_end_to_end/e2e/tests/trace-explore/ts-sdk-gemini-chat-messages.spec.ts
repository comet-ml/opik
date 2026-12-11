import { GoogleGenAI } from '@google/genai';
import { trackGemini } from 'opik-gemini';
import { test, expect } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { TracePayload, TrackedSpanRef } from '@e2e/core/backend';

/**
 * A `trackGemini`-wrapped client traces every message of a CHAT, and creating
 * the chat traces nothing (opik#10226, issue-10225).
 *
 * A `Chat` sends its turns through the models module it was constructed with,
 * which is the untracked one — so every `chat.sendMessage` was invisible to
 * Opik, while `chats.create` (which makes no API call at all) produced a
 * content-free trace of its own. 2.4.15 inverts both halves: `chats.create` is
 * no longer traced, and the chat it returns is given the TRACKED models module,
 * so each turn produces the trace and the `llm` span a direct call would.
 *
 * Driven on staging across the two versions: the same four stubbed calls
 * produced 2 traces on 2.4.14 and 4 on 2.4.15.
 *
 * ## What has to be asserted, and why by exhaustion
 *
 * Both failure directions are counts over the whole project, so every
 * assertion here is over the whole project rather than over the rows it
 * expected: too FEW traces is the pre-fix behaviour (the turns were not
 * traced), and too MANY is either the content-free `chats.create` trace coming
 * back or a streamed call logging a span per chunk. A read narrowed to the four
 * traces it was looking for could not see either.
 *
 * ## Why it is a spec rather than the PR's unit test
 *
 * The fix works by mutating a PRIVATE field on the chat object —
 * `Reflect.set(chat, "modelsModule", …)`, guarded by an equality check against
 * `sdk.models`. The PR's `chats.test.ts` drives it against a hand-built double,
 * so it cannot notice `@google/genai` renaming that field or constructing the
 * chat with something other than `ai.models`: the guard would simply stop
 * matching, the mutation would be skipped, and tracing would go quiet again
 * with nothing failing anywhere. That is a dependency-upgrade regression, which
 * only a spec driving the real client can catch.
 *
 * ## Deterministic and hermetic
 *
 * `geminiChatStub` serves both `:generateContent` and `:streamGenerateContent`
 * from 127.0.0.1 with no key and no network, so the answers, the counters, the
 * model and the resolved price are all fixed by the fixture, and the chat
 * history asserted below is whatever the client actually put on the wire.
 */
test.describe(
  'Trace Explore — the TypeScript Gemini tracker over a chat session',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    /** Four tracked calls, two flushes, an ingestion poll and a page read. */
    test.setTimeout(300_000);

    /** How long a trace may take to become queryable after the flush. */
    const TRACE_VISIBLE_TIMEOUT_MS = 120_000;

    /**
     * The four prompts, one per call, each a phrase no other one contains.
     *
     * They are how a trace is identified below. Not by name: every trace the
     * tracker writes here is called `GoogleGenAI.models`, chat turn and direct
     * call alike (asserted, not endorsed — see the step that reads it), so the
     * name cannot say which call a row came from. The payload can.
     */
    const FIRST_TURN = 'first question';
    const SECOND_TURN = 'second question';
    const STREAMED_TURN = 'third question streamed';
    const DIRECT_CALL = 'direct question';

    /** The name `trackGemini` gives every observation it writes for `ai.models`. */
    const TRACE_NAME = 'GoogleGenAI.models';

    /** The provider the tracker attributes a non-Vertex client to. */
    const GEMINI_PRICE_PROVIDER = 'google_ai';

    /**
     * `gemini-2.5-flash`'s published per-token rates, from the shipped price
     * table — spelled out as the sibling cost specs spell them out, so the
     * amount below is pinned to the table rather than to itself. The `gemini/`
     * and the bare row carry identical rates, so it does not depend on which
     * the resolver reaches.
     */
    const INPUT_RATE = 3e-7;
    const OUTPUT_RATE = 2.5e-6;

    /** The one trace in `traces` whose input carries `marker` and no later turn. */
    const theTraceFor = (
      traces: TracePayload[],
      marker: string,
      excluding: string[] = [],
    ): TracePayload => {
      const matches = traces.filter((trace) => {
        const input = JSON.stringify(trace.input ?? null);
        return input.includes(marker) && excluding.every((other) => !input.includes(other));
      });
      // `toHaveLength(1)` rather than `[0]`: an ambiguous match means the
      // payloads are not what this spec thinks they are, and taking the first
      // would silently assert against the wrong call.
      expect(
        matches.map((trace) => trace.id),
        `exactly one trace carries "${marker}"${excluding.length ? ` and none of ${excluding.join(', ')}` : ''}`,
      ).toHaveLength(1);
      return matches[0];
    };

    /** A turn of a chat's history, as the wire carries it. */
    const turns = (trace: TracePayload): Array<{ role: unknown; text: unknown }> => {
      const contents = (trace.input as { contents?: unknown } | null)?.contents;
      // Asserted rather than defaulted: a tracker that recorded no contents at
      // all is the pre-fix content-free trace, and `?? []` would turn that into
      // a comparison against an empty list.
      expect(
        Array.isArray(contents),
        `trace ${trace.id} records the chat history it sent as a contents array`,
      ).toBe(true);
      return (contents as Array<Record<string, unknown>>).map((content) => ({
        role: content.role,
        text: (content.parts as Array<{ text?: unknown }> | undefined)?.[0]?.text,
      }));
    };

    /** The answer text a span recorded, out of the candidates it stored. */
    const answerText = (span: TrackedSpanRef): unknown => {
      const candidates = (span.output as { candidates?: unknown } | null)?.candidates;
      expect(
        Array.isArray(candidates),
        `span ${span.id} stored the answer as a candidates array`,
      ).toBe(true);
      const parts = (candidates as Array<{ content?: { parts?: Array<{ text?: unknown }> } }>)[0]
        ?.content?.parts;
      expect(Array.isArray(parts), `span ${span.id} stored the answer's parts`).toBe(true);
      // Joined rather than `parts[0].text`: the streaming aggregation is
      // supposed to MERGE consecutive text parts into one, so a build that kept
      // three separate parts has to fail here rather than pass on the first.
      return (parts as Array<{ text?: unknown }>).map((part) => part.text).join('|');
    };

    test(
      'every chat message produces its own trace and llm span, and creating the chat produces none',
      { tag: ['@cap:traces.ts-sdk-gemini-tracker-usage'] },
      async ({ geminiChatStub, project, backendClient, page }) => {
        // QA: expected-to-fail on 2.4.15 because of the suite's own pinned
        // dependency, NOT because the product is wrong. The fix ships in
        // `opik-gemini` 2.4.15; `package.json` here asks for `^2.2.119` and the
        // lock resolves 2.3.9, whose published build carries no reference to
        // `modelsModule` at all — so the chat's turns go through the untracked
        // models module and `chats.create` is still traced. The project ends up
        // holding the two traces 2.4.14 wrote (the content-free create, and the
        // direct call) and the poll below sees 2 instead of 4; every step above
        // it passes, including the four stub requests and the threaded history
        // on the wire.
        //
        // 2.4.15 is not installable here: `.npmrc` sets `min-release-age=7` and
        // the version was published 2026-12-10, so npm refuses it until
        // 2026-12-17 ("No matching version found for opik-gemini@^2.4.15 with a
        // date before ..."). The behaviour itself was driven on staging against
        // `opik-gemini@2.4.15` during the release exploration — same four
        // stubbed calls, 2 traces on 2.4.14 and 4 on 2.4.15.
        //
        // Re-confirmed against the local stack built from this branch's head on
        // 2026-12-11: the installed `opik-gemini` is 2.3.9, whose `dist` carries
        // no `modelsModule` reference at all, and the poll below reports 2
        // traces where 4 are expected — i.e. this fails for the pinned
        // dependency and for nothing else.
        //
        // To settle it: from 2026-12-17 bump `opik-gemini` to `^2.4.15` (or
        // later — 2.4.16 and 2.4.17 are already published), or exempt it now the
        // way `apps/opik-frontend/.npmrc` exempts `opik-genui`
        // (`min-release-age-exclude[]=opik-gemini`) — it is a first-party
        // package, and the e2e suite exists to drive it in the release it ships
        // in. Then remove this `test.fail()`; Playwright reports it the moment
        // the test passes.
        test.fail();
        const stub = geminiChatStub;
        /** The usage map `parseUsage` must build from the stub's three counters. */
        const expectedUsage = {
          prompt_tokens: stub.usage.promptTokenCount,
          completion_tokens: stub.usage.candidatesTokenCount,
          total_tokens: stub.usage.totalTokenCount,
          'original_usage.promptTokenCount': stub.usage.promptTokenCount,
          'original_usage.candidatesTokenCount': stub.usage.candidatesTokenCount,
          'original_usage.totalTokenCount': stub.usage.totalTokenCount,
        };
        const expectedCost =
          stub.usage.promptTokenCount * INPUT_RATE +
          stub.usage.candidatesTokenCount * OUTPUT_RATE;

        const ai = new GoogleGenAI({
          // Not a credential: the stub never looks at it, and the client refuses
          // to construct without one.
          apiKey: 'stub-key-unused-by-the-local-stub',
          httpOptions: { baseUrl: stub.baseUrl },
        });
        // An explicit project-scoped Opik client, not the `projectName` option:
        // that option is carried on the tracker config and never reaches the
        // client, so a tracker given only a name logs to Default Project — a
        // shared project where these traces would be indistinguishable from the
        // tracker having written nothing, and one this suite must not write to.
        //
        // No `generationName` either, deliberately: the default naming is part
        // of what this spec records.
        const tracked = trackGemini(ai, { client: stub.opikClient });

        const chat = await test.step('Creating a chat calls nothing upstream', async () => {
          const created = tracked.chats.create({ model: stub.model });
          // `chats.create` is local — it builds an object. A stub request here
          // would mean the tracked proxy had turned it into a model call.
          expect(
            stub.served(),
            'creating a chat makes no request to the provider',
          ).toEqual([]);
          return created;
        });

        await test.step('Two chat turns, one streamed turn and one direct call', async () => {
          const first = await chat.sendMessage({ message: FIRST_TURN });
          expect(first.text, 'the first turn reached the stub').toBe(stub.reply);

          const second = await chat.sendMessage({ message: SECOND_TURN });
          expect(second.text, 'the second turn reached the stub').toBe(stub.reply);

          const stream = await chat.sendMessageStream({ message: STREAMED_TURN });
          const streamedChunks: string[] = [];
          // Consumed to completion: the tracker logs a streamed span when the
          // iterator ends, so a spec that stopped reading early would be
          // asserting on the partial-stream branch instead.
          for await (const chunk of stream) {
            streamedChunks.push(chunk.text ?? '');
          }
          expect(
            streamedChunks.join(''),
            'the streamed turn arrived in chunks that join to the whole answer',
          ).toBe(stub.streamedReply);

          const direct = await tracked.models.generateContent({
            model: stub.model,
            contents: DIRECT_CALL,
          });
          expect(direct.text, 'the pre-existing direct path still reached the stub').toBe(
            stub.reply,
          );

          // Both flushes, in this order. `tracked.flush()` drains the tracker's
          // own queue into the Opik client; `opikClient.flush()` puts it on the
          // wire. Skipping either leaves the traces unwritten.
          await tracked.flush();
          await stub.opikClient.flush();
        });

        await test.step('Exactly four requests reached the stub, on the two expected operations', async () => {
          expect(
            stub.countOf('generateContent'),
            'two chat turns and the direct call took the non-streaming operation',
          ).toBe(3);
          expect(
            stub.countOf('streamGenerateContent'),
            'and the streamed turn took the streaming one — a chat that sent every turn down ' +
              'one path would still be four calls, but not these four',
          ).toBe(1);
          expect(
            stub.unexpectedRequests(),
            'and nothing asked for a path or a model the stub does not serve',
          ).toEqual([]);
        });

        await test.step("The chat threaded its history, as the provider's own request bodies show", async () => {
          // Asserted on the wire as well as in Opik below, and for a reason:
          // this is what says the turns went through the real `Chat` object
          // rather than being four independent calls that happen to be traced.
          const bodies = stub
            .served()
            .map(({ body }) => (body.contents as Array<Record<string, unknown>> | undefined) ?? []);
          expect(
            bodies.map((contents) => contents.length),
            'turn one sends one content, turn two sends three, the streamed turn five, and the ' +
              'direct call one of its own',
          ).toEqual([1, 3, 5, 1]);
        });

        const traces = await test.step(
          'The project holds exactly four traces, one per call',
          async () => {
            await expect
              .poll(
                async () => (await backendClient.listTraceIds({ projectId: project.id })).length,
                {
                  message:
                    'the four traces the four calls wrote must be queryable before they are asserted on',
                  timeout: TRACE_VISIBLE_TIMEOUT_MS,
                  intervals: [2_000, 2_000, 5_000],
                },
              )
              .toBe(4);

            const ids = await backendClient.listTraceIds({ projectId: project.id });
            // Project-wide and exhaustive. Four is the whole claim: three is the
            // pre-fix behaviour with the chat's turns untraced, and five is the
            // content-free `chats.create` trace that 2.4.14 emitted.
            expect(
              ids,
              'four calls wrote four traces — no more, which is what says creating the chat ' +
                'wrote none of its own',
            ).toHaveLength(4);

            const payloads = await Promise.all(
              ids.map(async (id) => {
                const payload = await backendClient.getTracePayload(id);
                expect(payload, `trace ${id} must be readable by id`).not.toBeNull();
                return payload!;
              }),
            );
            // The `chats.create` trace 2.4.14 wrote carried `{}` — no contents
            // at all, because creating a chat has no input to record. So "every
            // trace in this project records contents" is the same claim as "the
            // create wrote nothing", stated without relying on the count.
            expect(
              payloads
                .filter((p) => (p.input as { contents?: unknown } | null)?.contents === undefined)
                .map((p) => p.id),
              'and none of them is content-free: a trace with no contents is a call that had ' +
                'no input to send, which is exactly what creating a chat is',
            ).toEqual([]);
            // Recorded, not endorsed: a chat turn and a direct call are
            // indistinguishable by name, which is why this spec identifies
            // traces by payload. Asserted so a change to it arrives as a review
            // conversation rather than silently.
            expect(
              [...new Set(payloads.map((p) => p.name))],
              'every observation the tracker writes for `ai.models` carries that one name',
            ).toEqual([TRACE_NAME]);
            return payloads;
          },
        );

        const byCall = await test.step('Each trace is the call its payload says it is', async () => {
          const first = theTraceFor(traces, FIRST_TURN, [SECOND_TURN, STREAMED_TURN]);
          const second = theTraceFor(traces, SECOND_TURN, [STREAMED_TURN]);
          const streamed = theTraceFor(traces, STREAMED_TURN);
          const direct = theTraceFor(traces, DIRECT_CALL);

          expect(
            turns(first),
            'the first turn sends just itself — the history is accumulated, not replayed whole',
          ).toEqual([{ role: 'user', text: FIRST_TURN }]);
          // The threading, as a reader of the trace sees it: the second turn
          // carries the first question AND the answer it got, then the new
          // question. A chat whose turns were traced but not threaded would
          // record one content here and be invisible to every count above.
          expect(
            turns(second),
            'the second turn carries the first exchange ahead of its own question',
          ).toEqual([
            { role: 'user', text: FIRST_TURN },
            { role: 'model', text: stub.reply },
            { role: 'user', text: SECOND_TURN },
          ]);
          expect(
            turns(streamed),
            'and the streamed turn carries both earlier exchanges ahead of its own',
          ).toEqual([
            { role: 'user', text: FIRST_TURN },
            { role: 'model', text: stub.reply },
            { role: 'user', text: SECOND_TURN },
            { role: 'model', text: stub.reply },
            { role: 'user', text: STREAMED_TURN },
          ]);
          // The direct call is not part of the chat, so its input must be the
          // bare prompt it was given — a tracker that had threaded the chat's
          // history into it would be logging a conversation that never happened.
          expect(
            (direct.input as { contents?: unknown }).contents,
            'the direct call records only its own prompt',
          ).toBe(DIRECT_CALL);

          return { first, second, streamed, direct };
        });

        await test.step('Each trace carries exactly one llm span, priced like the direct call', async () => {
          const spans = await backendClient.listTrackedSpans({ projectId: project.id });
          // Project-wide exhaustion, which is the only way to see a streamed
          // call that logged one span per chunk: four traces each holding a span
          // would still be four traces.
          expect(
            spans.map((span) => `${span.name} (${span.type})`),
            'four tracked calls wrote four spans and nothing else',
          ).toHaveLength(4);
          expect(
            [...new Set(spans.map((span) => span.type))],
            'each of them is an llm span',
          ).toEqual(['llm']);
          expect(
            spans.filter((span) => span.parentSpanId !== null).map((span) => span.id),
            'and each sits directly under its trace, so nothing logged a child of its own',
          ).toEqual([]);
          expect(
            [...spans.map((span) => span.traceId)].sort(),
            'one span per trace, no trace holding two',
          ).toEqual([...traces.map((trace) => trace.id)].sort());

          const spanOf = (traceId: string): TrackedSpanRef => {
            const found = spans.filter((span) => span.traceId === traceId);
            expect(found, `exactly one span under trace ${traceId}`).toHaveLength(1);
            return found[0];
          };

          for (const [label, trace] of Object.entries(byCall)) {
            const span = spanOf(trace.id);
            // The model is what the server prices on, and the tracker takes it
            // from the response's `modelVersion` rather than the request — so
            // the streamed span taking it from a chunk is worth asserting beside
            // the other three.
            expect(span.model, `the ${label} span records the model the answer reported`).toBe(
              stub.model,
            );
            expect(span.provider, `the ${label} span is attributed to the Gemini price alias`).toBe(
              GEMINI_PRICE_PROVIDER,
            );
            expect(span.usage, `the ${label} span carries a usage map`).not.toBeNull();
            // Whole-object, so a counter the tracker invented or dropped shows up
            // in the same failure as a wrong value — and identical across all
            // four, which is the claim: a traced chat turn is not a second-class
            // observation, it carries what the direct call carries.
            expect(
              span.usage!,
              `the ${label} span maps the stub's three counters the way the direct call's does`,
            ).toEqual(expectedUsage);
            expect(span.totalEstimatedCost, `the ${label} span was priced server-side`).not.toBeNull();
            expect(
              span.totalEstimatedCost!,
              `${stub.usage.promptTokenCount} x $${INPUT_RATE} + ` +
                `${stub.usage.candidatesTokenCount} x $${OUTPUT_RATE} = $${expectedCost}`,
            ).toBeCloseTo(expectedCost, 10);
          }

          expect(
            answerText(spanOf(byCall.streamed.id)),
            "the streamed turn's three chunks were merged into ONE text part on ONE span — " +
              'three parts here would mean the aggregation kept them apart',
          ).toBe(stub.streamedReply);
          for (const label of ['first', 'second', 'direct'] as const) {
            expect(
              answerText(spanOf(byCall[label].id)),
              `and the ${label} span stored the whole non-streamed answer`,
            ).toBe(stub.reply);
          }
        });

        await test.step('The Logs table shows the four turns, each reading as its own', async () => {
          const logs = new LogsPage(page);
          await logs.goto(project.id);
          await logs.waitForReady({ timeout: 60_000 });

          await expect(
            logs.traceRows,
            'the table renders a row per traced call and no others',
          ).toHaveCount(4, { timeout: 60_000 });
          expect(
            (await logs.readTraceIdsInOrder()).sort(),
            'and they are the four traces read back above, by id',
          ).toEqual([...traces.map((trace) => trace.id)].sort());
          expect(
            await logs.countTraces(),
            "the project's own trace count agrees with them",
          ).toBe(4);

          // Each row's Input cell has to read as its OWN turn. Asserted in both
          // directions per row: a payload column that rendered one shared value
          // for every row, or that resolved the wrong row's payload, satisfies
          // the positive half on its own.
          const firstInput = logs.payloadPreviewCell(byCall.first.id, 'input');
          await expect(firstInput, 'the first turn shows its question').toContainText(FIRST_TURN);
          await expect(
            firstInput,
            'and not the one that came after it, because it was not asked yet',
          ).not.toContainText(SECOND_TURN);

          const secondInput = logs.payloadPreviewCell(byCall.second.id, 'input');
          await expect(secondInput, 'the second turn shows its own question').toContainText(
            SECOND_TURN,
          );
          await expect(
            secondInput,
            'alongside the first — the conversation a user reads is threaded here too',
          ).toContainText(FIRST_TURN);

          const directInput = logs.payloadPreviewCell(byCall.direct.id, 'input');
          await expect(directInput, 'the direct call shows its own prompt').toContainText(
            DIRECT_CALL,
          );
          await expect(
            directInput,
            "and none of the chat's — it was never part of the conversation",
          ).not.toContainText(FIRST_TURN);

          // The streamed answer, as the user sees it: one cell holding the whole
          // joined text, told apart from the non-streamed answer beside it.
          await expect(
            logs.payloadPreviewCell(byCall.streamed.id, 'output'),
            'the streamed turn shows the aggregated answer',
          ).toContainText(stub.streamedReply);
          await expect(
            logs.payloadPreviewCell(byCall.first.id, 'output'),
            'and a non-streamed turn shows its own, which is a different sentence',
          ).toContainText(stub.reply);
          await expect(
            logs.payloadPreviewCell(byCall.first.id, 'output'),
            'so the two answers cannot be reading the same cell',
          ).not.toContainText(stub.streamedReply);
        });
      },
    );
  },
);
