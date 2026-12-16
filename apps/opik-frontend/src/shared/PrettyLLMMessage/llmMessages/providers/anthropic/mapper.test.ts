import { describe, it, expect } from "vitest";
import { LLMBlockDescriptor } from "../../types";
import { mapAnthropicMessages } from "./mapper";

const input = { fieldType: "input" as const };
const output = { fieldType: "output" as const };

const describeBlock = (block: LLMBlockDescriptor) => {
  switch (block.blockType) {
    case "text":
      return { text: block.props.children };
    case "code":
      return { label: block.props.label, code: block.props.code };
    case "image":
      return { images: block.props.images.map((i) => i.url) };
    default:
      return { blockType: block.blockType };
  }
};

describe("mapAnthropicMessages", () => {
  describe("input", () => {
    it("puts the system prompt first", () => {
      const result = mapAnthropicMessages(
        {
          system: [
            { type: "text", text: "You are a pirate." },
            { type: "text", text: "Be brief." },
          ],
          messages: [{ role: "user", content: "Hi" }],
        },
        input,
      );

      expect(result.messages.map((m) => m.role)).toEqual(["system", "user"]);
      expect(result.messages.map((m) => m.blocks.map(describeBlock))).toEqual([
        [{ text: "You are a pirate.\n\nBe brief." }],
        [{ text: "Hi" }],
      ]);
    });

    it("maps tool calls and results", () => {
      const result = mapAnthropicMessages(
        {
          messages: [
            { role: "user", content: "Weather in Paris?" },
            {
              role: "assistant",
              content: [
                { type: "text", text: "Let me check." },
                {
                  type: "tool_use",
                  id: "toolu_1",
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
                  tool_use_id: "toolu_1",
                  content: [{ type: "text", text: '{"temp": 18}' }],
                },
              ],
            },
            {
              role: "user",
              content: [
                {
                  type: "tool_result",
                  tool_use_id: "toolu_2",
                  content: "timeout",
                  is_error: true,
                },
                { type: "text", text: "Try again" },
              ],
            },
          ],
        },
        input,
      );

      expect(result.messages.map((m) => m.role)).toEqual([
        "user",
        "assistant",
        "tool",
        "user",
      ]);
      expect(result.messages[1].blocks.map(describeBlock)).toEqual([
        { text: "Let me check." },
        { label: "get_weather", code: '{\n  "city": "Paris"\n}' },
      ]);
      expect(result.messages[2].blocks.map(describeBlock)).toEqual([
        { label: "Tool result", code: '{\n  "temp": 18\n}' },
      ]);
      expect(result.messages[3].blocks.map(describeBlock)).toEqual([
        { label: "Tool error", code: "timeout" },
        { text: "Try again" },
      ]);
    });

    it("groups images and resolves their sources", () => {
      const result = mapAnthropicMessages(
        {
          messages: [
            {
              role: "user",
              content: [
                {
                  type: "image",
                  source: {
                    type: "base64",
                    media_type: "image/jpeg",
                    data: "/9j/4AAQ",
                  },
                },
                {
                  type: "image",
                  source: { type: "url", url: "https://example.com/a.png" },
                },
                {
                  type: "image",
                  source: { type: "base64", data: "[image_0]" },
                },
                { type: "text", text: "Compare them." },
              ],
            },
          ],
        },
        input,
      );

      expect(result.messages[0].blocks.map(describeBlock)).toEqual([
        {
          images: [
            "data:image/jpeg;base64,/9j/4AAQ",
            "https://example.com/a.png",
            "[image_0]",
          ],
        },
        { text: "Compare them." },
      ]);
    });
  });

  describe("output", () => {
    it("maps a Message with thinking, text, stop reason and usage", () => {
      const result = mapAnthropicMessages(
        {
          id: "msg_1",
          type: "message",
          role: "assistant",
          content: [
            {
              type: "thinking",
              thinking: "The user greets me.",
              signature: "s",
            },
            { type: "redacted_thinking", data: "abc" },
            { type: "text", text: "Ahoy!" },
          ],
          stop_reason: "end_turn",
          usage: {
            input_tokens: 10,
            output_tokens: 3,
            cache_read_input_tokens: 100,
            cache_creation_input_tokens: null,
          },
        },
        output,
      );

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].finishReason).toBe("end_turn");
      expect(result.messages[0].blocks.map(describeBlock)).toEqual([
        { label: "Thinking", code: "The user greets me." },
        { label: "Redacted thinking", code: "[redacted]" },
        { text: "Ahoy!" },
      ]);
      expect(result.usage).toEqual({
        prompt_tokens: 110,
        completion_tokens: 3,
        total_tokens: 113,
      });
    });

    it("maps the { content } the Python SDK logs", () => {
      const result = mapAnthropicMessages(
        { content: [{ type: "text", text: "Ahoy!" }] },
        output,
      );

      expect(result.messages[0].blocks.map(describeBlock)).toEqual([
        { text: "Ahoy!" },
      ]);
      expect(result.usage).toBeUndefined();
    });

    it("shows server tool results as JSON", () => {
      const block = {
        type: "web_search_tool_result",
        tool_use_id: "srvtoolu_1",
        content: [{ type: "web_search_result", url: "https://example.com" }],
      };
      const result = mapAnthropicMessages({ content: [block] }, output);

      expect(result.messages[0].blocks.map(describeBlock)).toEqual([
        {
          label: "web_search_tool_result",
          code: JSON.stringify(block, null, 2),
        },
      ]);
    });
  });

  it("returns nothing without a field type", () => {
    expect(mapAnthropicMessages({ content: [] }).messages).toEqual([]);
  });
});
