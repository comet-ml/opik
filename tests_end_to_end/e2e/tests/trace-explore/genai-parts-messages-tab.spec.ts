import {
  test,
  expect,
  GENAI_ALL_PARTS,
  GENAI_ALL_PARTS_INPUT_BLOCKS,
  GENAI_ALL_PARTS_OUTPUT_BLOCKS,
  GENAI_LABEL_ONLY,
  GENAI_PNG_BASE64,
} from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * OpenTelemetry GenAI semantic-convention messages — the ones that carry
 * `parts` instead of `content` — render in the trace panel's Messages tab and
 * preview in the Logs table's Input/Output cells (opik#9935 / OPIK-9164).
 *
 * `traces.messages-tab` was `covered: false` for this shape. The one spec that
 * opens the tab, `trace-panel-raw-html-sanitize.spec.ts`, drives an SDK-logged
 * OpenAI chat completion — `{messages:[{role,content}]}` in,
 * `{choices:[{message}]}` out — which takes the mapper's `content` branches and
 * says nothing at all about `parts`. Nothing in the estate reached
 * `mapGenAIParts` before this spec.
 *
 * Two things make the shape worth a spec of its own rather than a line in that
 * one:
 *
 * - **The contract is per-part and ordered.** Each part maps to its own block —
 *   text and reasoning as text, a `tool_call` and a `tool_call_response` as
 *   labelled code, an image or audio `blob` as media, and anything the mapper
 *   does not recognise as JSON so that nothing the agent sent is hidden. A
 *   mapper that emitted the right blocks in the wrong order, or dropped the
 *   unknown part instead of showing it, renders a plausible-looking
 *   conversation that is not the one that was logged.
 * - **The preview is a different function from the renderer.**
 *   `getGenAIPartsPreview` picks ONE line for the Logs cell: the last non-empty
 *   text part, else the last non-empty reasoning part, else a label for the last
 *   other part (`Tool call: <name>`, `[<modality>]`). That is the string on
 *   every row of everyone's daily route, and it is wrong silently.
 *
 * Both halves are asserted against the same seed, so the panel and the cell
 * cannot disagree about what was logged without one of them failing.
 *
 * Deterministic: the traces are written over `POST /v1/private/traces/batch`
 * with a fixed literal payload, no model is called, nothing reads the clock,
 * and every assertion is on a literal marker or on an element the mapper either
 * built or did not. See `genai-parts-traces.fixture.ts` for why the seed carries
 * two text parts per side.
 */
test.describe(
  'Trace Explore — OTel GenAI `parts` messages',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'the Messages tab renders every part kind, in the order the parts were logged',
      { tag: ['@cap:traces.messages-tab'] },
      async ({ genaiPartsTraces, page }) => {
        const logs = new LogsPage(page);

        const panel = await test.step('Open the all-parts trace', async () => {
          await logs.gotoTraces(genaiPartsTraces.project.id);
          await logs.waitForReady({ timeout: 90_000 });
          const opened = await logs.openTraceById(genaiPartsTraces.allParts.id);
          await opened.waitForFullyLoaded();
          return opened;
        });

        await test.step('The panel opens on Messages, with one turn per message', async () => {
          // Asserted as the SELECTED tab rather than clicked into: the tab being
          // the default is the observable half of `detectLLMMessages` having
          // claimed a `parts`-carrying trace, and a click would mask a build
          // that fell back to the Details tab.
          await expect(
            panel.messagesTab,
            'a GenAI-shaped trace must open on its Messages tab',
          ).toHaveAttribute('aria-selected', 'true');
          // Exactly one each, so every lookup below resolves to the turn it
          // names rather than to the first of several.
          await expect(panel.messageBody('User'), 'exactly one user turn').toHaveCount(1);
          await expect(
            panel.messageBody('Assistant'),
            'exactly one assistant turn',
          ).toHaveCount(1);
        });

        await test.step('The user turn rendered one block per part, in seed order', async () => {
          expect(
            await panel.readMessageBlockKinds('User'),
            'each input part maps to its own block, in the order it was logged',
          ).toEqual([...GENAI_ALL_PARTS_INPUT_BLOCKS]);

          // As an ordered array over every markdown body in the turn, not three
          // separate lookups: that is what says the two text parts and the
          // reasoning part rendered as three distinct blocks in these positions,
          // rather than being concatenated into one or re-ordered.
          await expect(
            panel.messageMarkdown('User'),
            'the text and reasoning parts render as text, in order',
          ).toHaveText([
            GENAI_ALL_PARTS.inputTextFirst,
            GENAI_ALL_PARTS.inputReasoning,
            GENAI_ALL_PARTS.inputTextLast,
          ]);
        });

        await test.step('The tool call rendered as a code block labelled with its name', async () => {
          const toolCall = panel.messageCodeBlock('User', GENAI_ALL_PARTS.inputToolName);
          await expect(
            toolCall,
            'the tool call is labelled with the tool name, not with a generic label',
          ).toHaveCount(1);
          await expect(
            panel.messageCodeBlockBody('User', GENAI_ALL_PARTS.inputToolName),
            "the tool call's own arguments are the code it renders",
          ).toContainText(GENAI_ALL_PARTS.inputToolArgs);
        });

        await test.step('The image blob rendered as an image carrying the bytes that were logged', async () => {
          const images = panel.messageImages('User');
          // An `<img>` at all is the assertion: `AttachmentThumbnail` renders a
          // lucide icon instead for anything it did not classify as an image,
          // and the mapper falls through to a JSON code block for a `blob` whose
          // modality it did not read — both of which satisfy "something
          // rendered".
          await expect(images, 'the blob part renders as exactly one image').toHaveCount(1);
          await expect(
            images,
            'the image carries the base64 payload that was logged, as a data URL',
          ).toHaveAttribute('src', `data:image/png;base64,${GENAI_PNG_BASE64}`);
        });

        await test.step('The unknown part type rendered as JSON rather than being dropped', async () => {
          const unknown = panel.messageCodeBlock('User', GENAI_ALL_PARTS.inputUnknownType);
          await expect(
            unknown,
            "a part type the mapper does not know is labelled with the part's own type",
          ).toHaveCount(1);
          const body = panel.messageCodeBlockBody('User', GENAI_ALL_PARTS.inputUnknownType);
          // Both keys: the block must be the whole part serialised, which is what
          // "nothing the agent sent is hidden" means — its `type` alone would
          // also be satisfied by a block that showed the label twice.
          await expect(body, 'the JSON block carries the part type').toContainText(
            `"type": "${GENAI_ALL_PARTS.inputUnknownType}"`,
          );
          await expect(body, 'the JSON block carries the part content').toContainText(
            `"content": "${GENAI_ALL_PARTS.inputUnknownContent}"`,
          );
        });

        await test.step('The assistant turn rendered reasoning, the tool result, and its text', async () => {
          expect(
            await panel.readMessageBlockKinds('Assistant'),
            'each output part maps to its own block, in the order it was logged',
          ).toEqual([...GENAI_ALL_PARTS_OUTPUT_BLOCKS]);

          await expect(
            panel.messageMarkdown('Assistant'),
            'the reasoning and both text parts render as text, in order',
          ).toHaveText([
            GENAI_ALL_PARTS.outputReasoning,
            GENAI_ALL_PARTS.outputTextFirst,
            GENAI_ALL_PARTS.outputTextLast,
          ]);

          // "Tool result" is the mapper's own label for a `tool_call_response`,
          // which carries no name of its own — unlike the request above, which is
          // labelled with the tool's name. Pinning the literal is the only way to
          // tell the response branch from the request branch in the DOM.
          const toolResult = panel.messageCodeBlock('Assistant', 'Tool result');
          await expect(
            toolResult,
            'the tool call response is labelled as a tool result',
          ).toHaveCount(1);
          await expect(
            panel.messageCodeBlockBody('Assistant', 'Tool result'),
            "the tool result's own response is the code it renders",
          ).toContainText(GENAI_ALL_PARTS.outputToolResult);
        });
      },
    );

    test(
      'a turn whose parts carry no text at all still renders each part as its own block',
      { tag: ['@cap:traces.messages-tab'] },
      async ({ genaiPartsTraces, page }) => {
        const logs = new LogsPage(page);

        const panel = await test.step('Open the label-only trace', async () => {
          await logs.gotoTraces(genaiPartsTraces.project.id);
          await logs.waitForReady({ timeout: 90_000 });
          const opened = await logs.openTraceById(genaiPartsTraces.labelOnly.id);
          await opened.waitForFullyLoaded();
          return opened;
        });

        await test.step('The panel still claims the trace and opens on Messages', async () => {
          // Worth its own assertion rather than being folded into the one above:
          // `detectLLMMessages` has to claim a message with no `content` key at
          // all, which is a different branch of the detector from a message that
          // has one.
          await expect(
            panel.messagesTab,
            'a turn with no content and only parts is still a conversation',
          ).toHaveAttribute('aria-selected', 'true');
          await expect(panel.messageBody('User')).toHaveCount(1);
          await expect(panel.messageBody('Assistant')).toHaveCount(1);
        });

        await test.step('The argument-less tool call is a code block labelled with its name', async () => {
          expect(
            await panel.readMessageBlockKinds('User'),
            'the tool call is the only block, and it is code',
          ).toEqual(['code']);
          await expect(
            panel.messageCodeBlock('User', GENAI_LABEL_ONLY.toolName),
            'a tool call with no arguments keeps its name as the label',
          ).toHaveCount(1);
        });

        await test.step('The audio blob is a player, not a JSON block', async () => {
          expect(
            await panel.readMessageBlockKinds('Assistant'),
            'an audio blob renders as an audio block rather than falling through to JSON',
          ).toEqual(['audio']);
        });
      },
    );

    test(
      'the Logs Input and Output cells preview the last text part, and label a turn that has none',
      { tag: ['@cap:traces.list-traces'] },
      async ({ genaiPartsTraces, page }) => {
        const logs = new LogsPage(page);
        const { allParts, labelOnly } = genaiPartsTraces;

        await test.step('Open the project Logs (Traces) table', async () => {
          await logs.gotoTraces(genaiPartsTraces.project.id);
          await logs.waitForReady({ timeout: 90_000 });
          await logs.waitForTraceRow(allParts.id);
          await logs.waitForTraceRow(labelOnly.id);
        });

        await test.step('The all-parts row previews the LAST text part on each side', async () => {
          // `toHaveText`, never `toContainText`: when no prettifier claims a
          // payload the cell falls back to the whole thing re-serialised as
          // indented JSON, which CONTAINS every marker here — so a containment
          // assertion would stay green through exactly the regression that
          // matters. The same reason the fallback test next door asserts the
          // exact string.
          //
          // And `inputTextLast` rather than `inputTextFirst`: the contract is the
          // last non-empty text part, and the seed carries two so the two answers
          // are different strings.
          await expect(
            logs.payloadPreviewCell(allParts.id, 'input'),
            'exactly one Input cell for this row',
          ).toHaveCount(1);
          await expect(
            logs.payloadPreviewCell(allParts.id, 'input'),
            "the Input preview is the last text part of the input's last user message",
          ).toHaveText(GENAI_ALL_PARTS.inputTextLast);
          await expect(
            logs.payloadPreviewCell(allParts.id, 'output'),
            "the Output preview is the last text part of the output's last assistant message",
          ).toHaveText(GENAI_ALL_PARTS.outputTextLast);
        });

        await test.step('The label-only row previews each side by its last part label', async () => {
          await expect(
            logs.payloadPreviewCell(labelOnly.id, 'input'),
            'a turn whose only part is a tool call previews as that tool call',
          ).toHaveText(`Tool call: ${GENAI_LABEL_ONLY.toolName}`);
          await expect(
            logs.payloadPreviewCell(labelOnly.id, 'output'),
            'a turn whose only part is an audio blob previews by its modality',
          ).toHaveText('[audio]');
        });
      },
    );
  },
);
