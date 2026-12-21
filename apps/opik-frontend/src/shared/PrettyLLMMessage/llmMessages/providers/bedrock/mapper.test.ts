import { describe, it, expect } from "vitest";
import { mapBedrockMessages } from "./mapper";
import { redactedThinkingBlock, thinkingBlock } from "../blocks";

describe("mapBedrockMessages", () => {
  describe("Input formats", () => {
    it("should put the system prompt first and map each turn", () => {
      const data = {
        system: [{ text: "You are a helpful assistant." }, { cachePoint: {} }],
        messages: [
          { role: "user", content: [{ text: "Hello" }, { cachePoint: {} }] },
          { role: "assistant", content: [{ text: "Hi there!" }] },
        ],
      };
      const result = mapBedrockMessages(data, { fieldType: "input" });

      expect(
        result.messages.map((m) => [m.id, m.role, m.blocks.length]),
      ).toEqual([
        ["input-0", "system", 1],
        ["input-1", "user", 1],
        ["input-2", "assistant", 1],
      ]);
      const system = result.messages[0].blocks[0];
      expect(system.blockType === "text" && system.props.children).toBe(
        "You are a helpful assistant.",
      );
    });

    it("should map tool calls and tool results", () => {
      const data = {
        messages: [
          { role: "user", content: [{ text: "Weather in Paris?" }] },
          {
            role: "assistant",
            content: [
              {
                toolUse: {
                  toolUseId: "tooluse_1",
                  name: "get_weather",
                  input: { city: "Paris" },
                },
              },
            ],
          },
          {
            role: "user",
            content: [
              {
                toolResult: {
                  toolUseId: "tooluse_1",
                  content: [{ json: { forecast: "rain" } }, { text: "done" }],
                  status: "success",
                },
              },
            ],
          },
        ],
      };
      const result = mapBedrockMessages(data, { fieldType: "input" });

      const toolUse = result.messages[1].blocks[0];
      expect(toolUse.blockType === "code" && toolUse.props).toEqual({
        code: JSON.stringify({ city: "Paris" }, null, 2),
        label: "get_weather",
      });

      expect(result.messages[2].role).toBe("tool");
      const toolResult = result.messages[2].blocks[0];
      expect(toolResult.blockType === "code" && toolResult.props).toEqual({
        code: `${JSON.stringify({ forecast: "rain" }, null, 2)}\ndone`,
        label: "Tool result",
      });
    });

    it("should map images, reasoning and documents", () => {
      const data = {
        messages: [
          {
            role: "user",
            content: [
              { image: { format: "png", source: { bytes: "iVBORw0KGgo=" } } },
              {
                document: {
                  format: "pdf",
                  name: "report",
                  source: { bytes: "JVBERi0=" },
                },
              },
            ],
          },
          {
            role: "assistant",
            content: [
              {
                reasoningContent: {
                  reasoningText: { text: "The user sent a report." },
                },
              },
            ],
          },
        ],
      };
      const result = mapBedrockMessages(data, { fieldType: "input" });

      const [image, document] = result.messages[0].blocks;
      expect(image.blockType === "image" && image.props).toEqual({
        images: [
          { url: "data:image/png;base64,iVBORw0KGgo=", name: "Image 1" },
        ],
      });
      expect(document.blockType === "code" && document.props).toEqual({
        code: JSON.stringify(
          { document: { format: "pdf", name: "report", source: {} } },
          null,
          2,
        ),
        label: "document",
      });

      expect(result.messages[1].blocks[0]).toEqual(
        thinkingBlock("The user sent a report."),
      );
    });
  });

  describe("Redacted reasoning", () => {
    it("should map redacted reasoning to a redacted thinking block", () => {
      const data = {
        messages: [
          { role: "user", content: [{ text: "Hi" }] },
          {
            role: "assistant",
            content: [
              { reasoningContent: { redactedContent: "ZW5jcnlwdGVk" } },
              { text: "Hello" },
            ],
          },
        ],
      };
      const result = mapBedrockMessages(data, { fieldType: "input" });

      expect(result.messages[1].blocks[0]).toEqual(redactedThinkingBlock());
    });
  });

  describe("Output formats", () => {
    it("should map the output message with its stop reason and usage", () => {
      const data = {
        output: {
          message: { role: "assistant", content: [{ text: "Hello!" }] },
        },
        stopReason: "end_turn",
        usage: { inputTokens: 12, outputTokens: 3, totalTokens: 15 },
      };
      const result = mapBedrockMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].id).toBe("output-0");
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].finishReason).toBe("end_turn");
      expect(result.usage).toEqual({
        prompt_tokens: 12,
        completion_tokens: 3,
        total_tokens: 15,
      });
    });

    it("should map the output the Opik SDK logs, without stop reason or usage", () => {
      const result = mapBedrockMessages(
        {
          output: {
            message: { role: "assistant", content: [{ text: "Hello!" }] },
          },
        },
        { fieldType: "output" },
      );

      expect(result.messages[0].finishReason).toBeUndefined();
      expect(result.usage).toBeUndefined();
    });
  });
});
