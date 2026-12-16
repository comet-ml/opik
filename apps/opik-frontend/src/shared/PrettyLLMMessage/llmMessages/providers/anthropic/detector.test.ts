import { describe, it, expect } from "vitest";
import { detectAnthropicFormat } from "./detector";

const input = { fieldType: "input" as const };
const output = { fieldType: "output" as const };
const hintedInput = { ...input, formatHint: "anthropic" as const };
const hintedOutput = { ...output, formatHint: "anthropic" as const };

describe("detectAnthropicFormat", () => {
  describe("input", () => {
    it("claims messages with a top-level system prompt", () => {
      const data = {
        system: "You are a pirate.",
        messages: [{ role: "user", content: "Hi" }],
      };
      expect(detectAnthropicFormat(data, input)).toBe(true);
    });

    it("claims system text blocks", () => {
      const data = {
        system: [{ type: "text", text: "Be brief.", cache_control: {} }],
        messages: [{ role: "user", content: "Hi" }],
      };
      expect(detectAnthropicFormat(data, input)).toBe(true);
    });

    it("claims a tool_use / tool_result exchange", () => {
      const data = {
        messages: [
          { role: "user", content: "Weather in Paris?" },
          {
            role: "assistant",
            content: [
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
              { type: "tool_result", tool_use_id: "toolu_1", content: "18C" },
            ],
          },
        ],
      };
      expect(detectAnthropicFormat(data, input)).toBe(true);
    });

    it("claims a base64 image block", () => {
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
                  data: "iVBOR",
                },
              },
              { type: "text", text: "What is this?" },
            ],
          },
        ],
      };
      expect(detectAnthropicFormat(data, input)).toBe(true);
    });

    it("leaves plain user/assistant messages to other formats without a hint", () => {
      const data = { messages: [{ role: "user", content: "Hi" }] };
      expect(detectAnthropicFormat(data, input)).toBe(false);
      expect(
        detectAnthropicFormat(
          {
            messages: [
              { role: "user", content: [{ type: "text", text: "Hi" }] },
            ],
          },
          input,
        ),
      ).toBe(false);
    });

    it("claims plain user/assistant messages with the anthropic hint", () => {
      const data = { messages: [{ role: "user", content: "Hi" }] };
      expect(detectAnthropicFormat(data, hintedInput)).toBe(true);
    });

    it.each([
      [
        "a system role message",
        { messages: [{ role: "system", content: "Be brief." }] },
      ],
      [
        "a tool role message",
        { messages: [{ role: "tool", tool_call_id: "c1", content: "18C" }] },
      ],
      [
        "OpenAI tool_calls",
        {
          messages: [
            {
              role: "assistant",
              content: null,
              tool_calls: [{ id: "c1", type: "function", function: {} }],
            },
          ],
        },
      ],
      [
        "an image_url part",
        {
          messages: [
            {
              role: "user",
              content: [{ type: "image_url", image_url: { url: "x" } }],
            },
          ],
        },
      ],
      ["LangChain messages", { messages: [{ type: "human", content: "Hi" }] }],
      ["an empty message list", { messages: [] }],
    ])("rejects %s even with the hint", (_, data) => {
      expect(detectAnthropicFormat(data, hintedInput)).toBe(false);
    });
  });

  describe("output", () => {
    const message = {
      id: "msg_1",
      type: "message",
      role: "assistant",
      model: "claude-sonnet-4-5",
      content: [{ type: "text", text: "Ahoy!" }],
      stop_reason: "end_turn",
      usage: { input_tokens: 10, output_tokens: 3 },
    };

    it("claims a complete Message", () => {
      expect(detectAnthropicFormat(message, output)).toBe(true);
    });

    it("claims a tool_use reply without other fields", () => {
      const data = {
        content: [{ type: "tool_use", id: "toolu_1", name: "f", input: {} }],
      };
      expect(detectAnthropicFormat(data, output)).toBe(true);
    });

    it("needs the hint for the { content } the Python SDK logs", () => {
      // Also the shape of an MCP tool result
      const data = { content: [{ type: "text", text: "Ahoy!" }] };
      expect(detectAnthropicFormat(data, output)).toBe(false);
      expect(detectAnthropicFormat(data, hintedOutput)).toBe(true);
    });

    it.each([
      ["OpenAI choices", { choices: [], content: [] }],
      ["a user role", { role: "user", content: [{ type: "text", text: "x" }] }],
      [
        "an unknown block type",
        { content: [{ type: "resource", resource: {} }] },
      ],
      ["string content", { content: "Ahoy!" }],
    ])("rejects %s", (_, data) => {
      expect(detectAnthropicFormat(data, hintedOutput)).toBe(false);
    });
  });

  it("rejects data without a field type", () => {
    expect(
      detectAnthropicFormat({
        system: "x",
        messages: [{ role: "user", content: "x" }],
      }),
    ).toBe(false);
  });
});
