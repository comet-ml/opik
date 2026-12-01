import { test, expect } from '@e2e/fixtures';
import type {
  OtelStructuredAttributeSpansRef,
  OtelStructuredMessage,
  OtelStructuredPayload,
} from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { BackendClient, SpanPayload } from '@e2e/core/backend';

/**
 * Structured OTLP attribute values surviving ingestion, and reaching the trace
 * panel's Details tab (OPIK-9428 / opik#9911).
 *
 * `extractToJsonColumn` converted an OTLP `AnyValue` by case. Before #9911 only
 * the scalar cases and a string-element array were handled: an array was read
 * with `getStringValue()` per element, so a typed array became `[""]` per
 * element, and a top-level `kvlistValue` or `bytesValue` fell into a `default`
 * branch that logged a warning and stored NOTHING.
 *
 * That is silent wrongness of the worst shape, and it is why this is worth a
 * permanent spec. The export answers 200. The span is stored, named, timed and
 * typed `llm`. The trace renders. The Details tab shows an Input and an Output
 * and a Metadata section. Nothing anywhere is empty or red — the values are
 * just not the ones the sender sent, and a key the sender set is missing
 * altogether. An OTLP sender following the GenAI semantic conventions puts
 * `gen_ai.input.messages` and `gen_ai.output.messages` on the wire as exactly
 * this shape (an array of kvlists: a role and a list of typed parts), so the
 * span people open to read a conversation held `{"messages":[""]}`.
 *
 * The estate could not express this before. `toOtelAnyValue` emits only
 * `stringValue` and `intValue`, so no spec sent a structured `AnyValue` at all;
 * `anyValueAttributes` on `OtelSpanSeed` is what this needed.
 *
 * The fixture exports TWO spans into one trace, carrying the same logical
 * payload in two encodings — the structured cases, and the JSON-string case
 * that `STRING_VALUE` branch already handled and #9911 does not touch. The
 * control is what makes the first test a claim about the new mapping rather
 * than about this spec's own idea of correct JSON: the two must store
 * byte-identical payloads, so a mapping that re-encoded (an int as `"7"`, a
 * kvlist as an array of pairs, bytes as hex) fails against a branch nobody
 * changed. It is also the reference for the UI half.
 *
 * DELIBERATELY NOT ASSERTED: which tab the panel opens on, and anything the
 * Messages tab renders. `isOpenAIMessage` accepts a message on its `role`
 * alone, so `detectLLMMessages` claims this shape and Messages becomes the
 * default tab — but no mapper under `PrettyLLMMessage/` handles `parts`, so
 * both turns draw as empty bubbles with the text absent from the tab's DOM.
 * Exploration localised that to the panel and not to this PR: the stringified
 * control, on the untouched branch, renders identically empty. It is a real
 * pre-existing gap awaiting a human decision on which side moves (teach the
 * mapper `parts`, or tighten the detector so the panel falls back to Details),
 * and either fix changes the default tab. So asserting the correct Messages
 * behaviour would fail today for a reason this PR did not cause, asserting the
 * current behaviour would pin a defect, and asserting the default tab would
 * break on the fix. `openDetailsTab()` is idempotent, which is what lets this
 * spec stay silent on all three.
 */

/**
 * The lines a message section renders, in the panel's default YAML mode.
 *
 * Built from the seeded message rather than hard-coded, so the values are the
 * fixture's and only the STRUCTURE is this spec's claim. The shape assertion is
 * not a formality: the renderer is driven off one message with one part, and a
 * fixture that grew a second of either would otherwise be described by a line
 * list shorter than the payload — which the exhaustive comparison below would
 * then read as the UI having dropped something.
 */
function messageSectionLines(message: OtelStructuredMessage): string[] {
  expect(
    message.parts,
    'the renderer below describes a single-part message; a longer one needs more lines',
  ).toHaveLength(1);
  return [
    'messages:',
    `  - role: ${message.role}`,
    '    parts:',
    `      - type: ${message.parts[0].type}`,
    `        content: ${message.parts[0].content}`,
  ];
}

/**
 * The lines the Metadata section renders, in the panel's default YAML mode.
 *
 * `String(value)` per array element is the point of the `mixed` block: YAML
 * writes `7`, `true` and `0.5` unquoted and writes the string element unquoted
 * too, so this cannot tell an int from a stringified int — that distinction is
 * asserted at the API, where the JSON types are visible. What it CAN tell, and
 * what the pre-#9911 failure looks like, is four empty list entries.
 */
function metadataSectionLines(metadata: OtelStructuredPayload['metadata']): string[] {
  return [
    'mixed:',
    ...metadata.mixed.map((element) => `  - ${String(element)}`),
    `bytes: ${metadata.bytes}`,
    'nested:',
    `  a: ${metadata.nested.a}`,
    '  b:',
    `    c: ${metadata.nested.b.c}`,
  ];
}

/**
 * Both exported spans' whole stored payloads, by name, once both are queryable.
 *
 * The population is asserted twice over — the envelope's `total` and the
 * listing's own length — and then the name set exactly. A read that also
 * returned a span from elsewhere in the project would still find both seeded
 * ones and pass a lookup; and the equality between the two encodings is only
 * meaningful if the two spans compared are the two that were seeded.
 */
async function readExportedSpans(
  backendClient: BackendClient,
  projectId: string,
  seed: OtelStructuredAttributeSpansRef,
): Promise<Map<string, SpanPayload>> {
  const expectedNames = [seed.structuredSpanName, seed.controlSpanName];

  await expect
    .poll(
      async () =>
        (await backendClient.listSpansPage({ projectId, traceId: seed.traceId })).total,
      { timeout: 60_000, intervals: [500, 1_000, 2_000] },
    )
    .toBe(expectedNames.length);

  const listed = await backendClient.listSpansPage({ projectId, traceId: seed.traceId });
  expect(listed.spans, 'the trace carries exactly the two exported spans').toHaveLength(
    expectedNames.length,
  );
  expect(listed.spans.map((span) => span.name).sort()).toEqual([...expectedNames].sort());

  const payloads = new Map<string, SpanPayload>();
  for (const span of listed.spans) {
    const payload = await backendClient.getSpanPayload(span.id);
    // `getSpanPayload` answers null for a 404. An absent span here is a seed
    // that half landed, which must fail rather than become an `undefined` the
    // assertions below would have to code around.
    expect(payload, `GET /v1/private/spans/${span.id} (${span.name}) must answer`).not.toBeNull();
    payloads.set(span.name, payload!);
  }
  return payloads;
}

/** One seeded span's payload, asserted present before it is returned. */
function spanNamed(
  payloads: Map<string, SpanPayload>,
  name: string,
): SpanPayload {
  const payload = payloads.get(name);
  expect(payload, `span '${name}' reached the backend`).toBeDefined();
  return payload!;
}

test.describe(
  'OTel ingestion — structured attribute values stored as JSON and rendered on the Details tab',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'A kvlist, a typed array and a bytes attribute are stored as JSON, identically to their stringified control',
      { tag: ['@cap:traces.otel-structured-attribute-values'] },
      async ({ otelStructuredAttributeSpans: seed, project, backendClient }) => {
        // No page. The subject is what the ingestion endpoint made of an
        // attribute encoding, and the panel renders whatever came out of it —
        // so reading this through a browser would add a rendering failure mode
        // to an assertion about a mapping. The panel is the test below, over
        // these same spans.
        const payloads = await test.step('Read both exported spans back once both are queryable', async () =>
          readExportedSpans(backendClient, project.id, seed));

        const structured = spanNamed(payloads, seed.structuredSpanName);
        const control = spanNamed(payloads, seed.controlSpanName);

        await test.step('Both spans are typed llm, so the gen_ai.{input,output}. rules really applied', async () => {
          // `gen_ai.input.` and `gen_ai.output.` are the only rules that type a
          // span `llm`, so this is the observable half of those rules having
          // matched at all. Without it, an input that arrived in the DEFAULT
          // bucket instead — which is what an unmatched key does — would leave
          // `input` null, and a null-vs-null comparison between the two spans
          // would satisfy the equality below while nothing had been mapped.
          for (const [name, span] of [
            [seed.structuredSpanName, structured],
            [seed.controlSpanName, control],
          ] as const) {
            expect(span.type, `${name} must be typed llm by the gen_ai rules`).toBe('llm');
          }
        });

        await test.step("The structured span's input and output are the nested message objects, whole", async () => {
          // The whole object, not a path into it. `gen_ai.input.messages` is a
          // prefix rule whose stripped suffix is the storage key, so `input`
          // must be exactly `{messages: […]}` — a mapper that merged the array
          // in at the top level, or kept the full attribute key, or added a
          // sibling, is as wrong as one that lost the text, and only a whole
          // comparison sees all three.
          //
          // Pre-#9911 this was `{"messages":[""]}`: the export was accepted,
          // the span stored, and the conversation gone.
          expect(structured.input, 'gen_ai.input.messages as an array of kvlists').toEqual(
            seed.payload.input,
          );
          expect(structured.output, 'gen_ai.output.messages as an array of kvlists').toEqual(
            seed.payload.output,
          );
        });

        await test.step("The structured span's metadata is exactly its three attributes", async () => {
          // Whole again, and here it also pins what must NOT be there: no
          // `integration` key (the fixture sends no instrumentation scope), and
          // no leaked `opik.trace_id`, which is a DROP rule. A metadata bucket
          // that grew a key is how an attribute the mapper was meant to consume
          // ends up on display.
          expect(structured.metadata, 'the three opik.metadata.* attributes').toEqual(
            seed.payload.metadata,
          );
        });

        await test.step("Each element of the typed array kept its own JSON type", async () => {
          // `toEqual` above already distinguishes 7 from "7". This states the
          // same fact as a type list because it is the one the PR is about: the
          // old `getStringValue()` read flattened EVERY element of EVERY array
          // to the empty string, so a per-element type is the difference
          // between a mapping that converts and one that stringifies.
          const mixed = structured.metadata?.mixed;
          expect(Array.isArray(mixed), 'metadata.mixed is a JSON array').toBe(true);
          expect((mixed as unknown[]).map((element) => typeof element)).toEqual([
            'number',
            'boolean',
            'number',
            'string',
          ]);
        });

        await test.step('The bytes attribute is present and base64-decodes to the exact payload', async () => {
          // Two claims, and the first is the one the old `default` branch
          // failed: the key is THERE. A dropped attribute is indistinguishable
          // from one that was never sent, which is why it survived so long.
          //
          // The decode is what makes the value a claim about the payload rather
          // than about base64: a truncated or re-encoded blob is still a
          // well-formed base64 string, and would still render on the Details
          // tab as a plausible one.
          const stored = structured.metadata?.bytes;
          expect(typeof stored, 'metadata.bytes survived the export as a string').toBe('string');
          expect(
            Buffer.from(stored as string, 'base64').toString('utf8'),
            'the stored base64 must decode back to the exported bytes',
          ).toBe(seed.payload.bytesPlaintext);
        });

        await test.step('The top-level kvlist is stored as an object', async () => {
          // The other half of the old `default` branch, and a separate shape
          // from a kvlist nested INSIDE an array: this one is the whole
          // attribute value.
          expect(structured.metadata?.nested, 'a top-level kvlist becomes a JSON object').toEqual(
            seed.payload.metadata.nested,
          );
        });

        await test.step('The stringified control stored the identical payload', async () => {
          // The discriminating comparison, and the reason the control span is
          // seeded. Both spans sent the same logical payload; one took the
          // branch #9911 rewrote and one took the branch it did not. They have
          // to agree exactly, which is a fact neither side of this spec gets to
          // define — so a new mapping that stores something self-consistent but
          // differently shaped from everything already in the estate fails
          // here, and a future divergence between the two encodings becomes
          // visible instead of arguable.
          expect(control.input, 'the JSON-string encoding stores the same input').toEqual(
            structured.input,
          );
          expect(control.output, 'the JSON-string encoding stores the same output').toEqual(
            structured.output,
          );
          expect(control.metadata, 'the JSON-string encoding stores the same metadata').toEqual(
            structured.metadata,
          );
        });
      },
    );

    test(
      "The trace panel's Details tab renders each structured value in its own section",
      { tag: ['@cap:traces.details-tab'] },
      async ({ otelStructuredAttributeSpans: seed, project, backendClient, page }) => {
        const payloads = await test.step('The export really stored the payload the panel is about to be read for', async () => {
          // A UI assertion over a seed that silently failed is a test that
          // cannot fail: the lines below would simply never appear, and the
          // wait for them would be indistinguishable from a rendering bug. So
          // the storage claim is settled at the API first, and only then is the
          // browser opened — the Details tab is being asserted to RENDER what
          // the API says is there, which is the claim that is actually about
          // the UI.
          const read = await readExportedSpans(backendClient, project.id, seed);
          const structured = spanNamed(read, seed.structuredSpanName);
          expect(structured.input).toEqual(seed.payload.input);
          expect(structured.output).toEqual(seed.payload.output);
          expect(structured.metadata).toEqual(seed.payload.metadata);
          return read;
        });

        const logs = new LogsPage(page);
        const panel = await test.step('Open the exported trace and select the structured span', async () => {
          await logs.goto(project.id);
          await logs.waitForReady();
          const opened = await logs.openTraceById(seed.traceId);
          await opened.waitForFullyLoaded();
          await opened.waitForSpanTreeNodes([seed.structuredSpanName, seed.controlSpanName]);
          await opened.selectSpan(seed.structuredSpanName);
          // Pin the assertions to the span actually selected. `selectSpan` only
          // waits for SOME span to be in the URL, and the control span beside
          // this one renders the identical payload — so a click that left the
          // viewer on it would satisfy every line below and give a test that
          // cannot fail.
          await expect
            .poll(() => new URL(page.url()).searchParams.get('span'), {
              message: `the panel must be showing '${seed.structuredSpanName}' itself`,
            })
            .toBe(spanNamed(payloads, seed.structuredSpanName).id);
          await opened.openDetailsTab();
          return opened;
        });

        await test.step('The Input section renders the user turn and nothing else', async () => {
          // Exhaustive, per section. A marker lookup would pass for a payload
          // that landed in the wrong field — the text is somewhere in the panel
          // either way — and would pass for one that arrived with extra keys.
          // The whole line list says both which values the section drew and
          // that it drew no others.
          expect(await panel.codeBlockLines('Input')).toEqual(
            messageSectionLines(seed.payload.input.messages[0]),
          );
        });

        await test.step('The Output section renders the assistant turn and nothing else', async () => {
          // The input and output turns differ in role and in text, so this is
          // also what catches the two being swapped or one being written into
          // both — which the API test cannot see from `input` alone.
          expect(await panel.codeBlockLines('Output')).toEqual(
            messageSectionLines(seed.payload.output.messages[0]),
          );
        });

        await test.step('The Metadata section renders all three attributes and nothing else', async () => {
          // The four typed array elements, the base64 string and the nested
          // object, in one comparison. Two of these three attributes did not
          // reach storage at all before #9911, so a section that renders two
          // keys where three were sent is precisely the regression.
          expect(await panel.codeBlockLines('Metadata')).toEqual(
            metadataSectionLines(seed.payload.metadata),
          );
        });
      },
    );
  },
);
