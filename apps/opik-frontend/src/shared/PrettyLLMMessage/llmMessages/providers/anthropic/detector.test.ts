import { describe, it, expect } from "vitest";
import { detectAnthropicFormat } from "./detector";

describe("detectAnthropicFormat", () => {
  describe("Input formats", () => {
    it("should detect a request with a top-level system prompt", () => {
      const data = {
        system: "You are a helpful assistant.",
        messages: [{ role: "user", content: "Hello" }],
      };
      expect(detectAnthropicFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect a system prompt given as text blocks", () => {
      const data = {
        system: [
          {
            type: "text",
            text: "You are a pirate.",
            cache_control: { type: "ephemeral" },
          },
        ],
        messages: [{ role: "user", content: "Hi" }],
      };
      expect(detectAnthropicFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect a tool round trip", () => {
      const data = {
        messages: [
          { role: "user", content: "Weather in Paris?" },
          {
            role: "assistant",
            content: [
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
              { type: "tool_result", tool_use_id: "toolu_01", content: "rain" },
            ],
          },
        ],
      };
      expect(detectAnthropicFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect a base64 image block", () => {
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
              { type: "text", text: "What is this?" },
            ],
          },
        ],
      };
      expect(detectAnthropicFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should leave a plain text conversation to the OpenAI format", () => {
      const data = {
        messages: [
          { role: "user", content: "Hello" },
          { role: "assistant", content: [{ type: "text", text: "Hi" }] },
        ],
      };
      expect(detectAnthropicFormat(data, { fieldType: "input" })).toBe(false);
    });

    it("should not detect OpenAI requests", () => {
      expect(
        detectAnthropicFormat(
          {
            messages: [
              { role: "system", content: "Be brief." },
              {
                role: "user",
                content: [
                  {
                    type: "image_url",
                    image_url: { url: "https://example.com/a.png" },
                  },
                ],
              },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(
        detectAnthropicFormat(
          {
            messages: [
              { role: "user", content: "Hi" },
              {
                role: "tool",
                tool_call_id: "call_1",
                content: "rain",
              },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(false);
    });
  });

  describe("Output formats", () => {
    it("should detect the content blocks the Opik SDK logs", () => {
      const data = {
        content: [
          { type: "thinking", thinking: "The user greets me.", signature: "x" },
          { type: "text", text: "Hello!" },
        ],
      };
      expect(detectAnthropicFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should detect a whole Messages API response", () => {
      const data = {
        id: "msg_01",
        type: "message",
        role: "assistant",
        model: "claude-sonnet-4-5",
        content: [{ type: "text", text: "Hello!" }],
        stop_reason: "end_turn",
        usage: { input_tokens: 10, output_tokens: 3 },
      };
      expect(detectAnthropicFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should not detect other outputs", () => {
      expect(
        detectAnthropicFormat(
          {
            choices: [{ message: { role: "assistant", content: "Hi" } }],
          },
          { fieldType: "output" },
        ),
      ).toBe(false);
      expect(
        detectAnthropicFormat(
          { content: [{ type: "image_url", image_url: {} }] },
          { fieldType: "output" },
        ),
      ).toBe(false);
      expect(
        detectAnthropicFormat({ content: "Hello" }, { fieldType: "output" }),
      ).toBe(false);
    });
  });

  it("should not detect without a field type", () => {
    expect(
      detectAnthropicFormat({ content: [{ type: "text", text: "Hi" }] }),
    ).toBe(false);
  });
});
