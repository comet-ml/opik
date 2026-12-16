import { describe, it, expect } from "vitest";
import { mapAnthropicMessages } from "./mapper";

describe("mapAnthropicMessages", () => {
  describe("Input formats", () => {
    it("should put the system prompt first and map each turn", () => {
      const data = {
        system: [
          { type: "text", text: "You are a pirate." },
          { type: "text", text: "Be brief." },
        ],
        messages: [
          { role: "user", content: "Hello" },
          { role: "assistant", content: [{ type: "text", text: "Ahoy!" }] },
        ],
      };
      const result = mapAnthropicMessages(data, { fieldType: "input" });

      expect(result.messages.map((m) => [m.id, m.role])).toEqual([
        ["input-0", "system"],
        ["input-1", "user"],
        ["input-2", "assistant"],
      ]);
      expect(
        result.messages[0].blocks.map((b) =>
          b.blockType === "text" ? b.props.children : b.blockType,
        ),
      ).toEqual(["You are a pirate.", "Be brief."]);
      const reply = result.messages[2].blocks[0];
      expect(reply.blockType === "text" && reply.props.children).toBe("Ahoy!");
    });

    it("should map tool calls and tool results", () => {
      const data = {
        messages: [
          { role: "user", content: "Weather in Paris?" },
          {
            role: "assistant",
            content: [
              { type: "text", text: "Let me check." },
              {
                type: "tool_use",
                id: "toolu_01",
                name: "get_weather",
                input: { city: "Paris" },
              },
            ],
          },
          {
            role: "user",
            content: [
              {
                type: "tool_result",
                tool_use_id: "toolu_01",
                content: [{ type: "text", text: '{"forecast": "rain"}' }],
              },
            ],
          },
        ],
      };
      const result = mapAnthropicMessages(data, { fieldType: "input" });

      const [toolUse] = result.messages[1].blocks.slice(1);
      expect(toolUse.blockType).toBe("code");
      if (toolUse.blockType === "code") {
        expect(toolUse.props).toEqual({
          code: JSON.stringify({ city: "Paris" }, null, 2),
          label: "get_weather",
        });
      }

      expect(result.messages[2].role).toBe("tool");
      const toolResult = result.messages[2].blocks[0];
      expect(toolResult.blockType === "code" && toolResult.props).toEqual({
        code: JSON.stringify({ forecast: "rain" }, null, 2),
        label: "Tool result",
      });
    });

    it("should map images, thinking and unknown blocks", () => {
      const data = {
        messages: [
          {
            role: "user",
            content: [
              {
                type: "image",
                source: {
                  type: "base64",
                  media_type: "image/png",
                  data: "iVBORw0KGgo=",
                },
              },
              {
                type: "image",
                source: { type: "url", url: "https://example.com/cat.jpg" },
              },
              {
                type: "document",
                title: "report.pdf",
                source: {
                  type: "base64",
                  media_type: "application/pdf",
                  data: "JVBERi0=",
                },
              },
            ],
          },
          {
            role: "assistant",
            content: [
              { type: "thinking", thinking: "A cat.", signature: "sig" },
              { type: "redacted_thinking", data: "abc" },
            ],
          },
        ],
      };
      const result = mapAnthropicMessages(data, { fieldType: "input" });

      const [base64Image, urlImage, document] = result.messages[0].blocks;
      expect(base64Image.blockType === "image" && base64Image.props).toEqual({
        images: [
          { url: "data:image/png;base64,iVBORw0KGgo=", name: "Image 1" },
        ],
      });
      expect(urlImage.blockType === "image" && urlImage.props).toEqual({
        images: [{ url: "https://example.com/cat.jpg", name: "Image 2" }],
      });
      expect(document.blockType === "code" && document.props).toEqual({
        code: JSON.stringify(
          {
            type: "document",
            title: "report.pdf",
            source: { type: "base64", media_type: "application/pdf" },
          },
          null,
          2,
        ),
        label: "document",
      });

      const [thinking, redacted] = result.messages[1].blocks;
      expect(thinking.blockType === "text" && thinking.props.children).toBe(
        "A cat.",
      );
      expect(redacted.blockType === "code" && redacted.props.label).toBe(
        "redacted_thinking",
      );
    });

    it("should keep attachment placeholders as the image URL", () => {
      const data = {
        system: "Describe images.",
        messages: [
          {
            role: "user",
            content: [
              {
                type: "image",
                source: {
                  type: "base64",
                  media_type: "image/png",
                  data: "[image_0]",
                },
              },
            ],
          },
        ],
      };
      const result = mapAnthropicMessages(data, { fieldType: "input" });

      const image = result.messages[1].blocks[0];
      expect(image.blockType === "image" && image.props).toEqual({
        images: [{ url: "[image_0]", name: "[image_0]" }],
      });
    });
  });

  describe("Output formats", () => {
    it("should map the content blocks the Opik SDK logs", () => {
      const result = mapAnthropicMessages(
        { content: [{ type: "text", text: "Hello!" }] },
        { fieldType: "output" },
      );

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].id).toBe("output-0");
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].finishReason).toBeUndefined();
      expect(result.usage).toBeUndefined();
    });

    it("should read the stop reason and the usage, cache included, of a whole response", () => {
      const result = mapAnthropicMessages(
        {
          id: "msg_01",
          type: "message",
          role: "assistant",
          content: [{ type: "text", text: "Hello!" }],
          stop_reason: "end_turn",
          usage: {
            input_tokens: 10,
            cache_read_input_tokens: 90,
            cache_creation_input_tokens: 0,
            output_tokens: 3,
          },
        },
        { fieldType: "output" },
      );

      expect(result.messages[0].finishReason).toBe("end_turn");
      expect(result.usage).toEqual({
        prompt_tokens: 100,
        completion_tokens: 3,
        total_tokens: 103,
      });
    });
  });
});
