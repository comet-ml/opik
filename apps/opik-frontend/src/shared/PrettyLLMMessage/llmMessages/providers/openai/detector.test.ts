import { describe, it, expect } from "vitest";
import { detectOpenAIFormat } from "./detector";

describe("detectOpenAIFormat", () => {
  describe("Input formats", () => {
    it("should detect standard OpenAI input format", () => {
      const data = {
        messages: [
          { role: "user", content: "Hello" },
          { role: "assistant", content: "Hi there!" },
        ],
      };
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect direct array format", () => {
      const data = [
        { role: "user", content: "Hello" },
        { role: "assistant", content: "Hi there!" },
      ];
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect custom input format with text/files", () => {
      const data = {
        input: [
          {
            role: "system",
            text: "You are a helpful assistant",
            files: [],
          },
          {
            role: "user",
            text: "What is 2+2?",
            files: [],
          },
        ],
      };
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect GenAI semantic-convention messages, including tool responses", () => {
      const data = {
        messages: [
          {
            role: "user",
            parts: [{ type: "text", content: "Weather in Paris?" }],
          },
          {
            role: "assistant",
            parts: [{ type: "tool_call", id: "call_1", name: "get_weather" }],
          },
          {
            role: "tool",
            parts: [
              { type: "tool_call_response", id: "call_1", response: "rain" },
            ],
          },
        ],
      };
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect GenAI messages logged with system instructions and other keys", () => {
      const data = {
        messages: [
          { role: "user", parts: [{ type: "text", content: "Summarise" }] },
        ],
        input: "Summarise",
        text_without_html: "Summarise",
        stream: false,
        "gen_ai.system_instructions": [
          { type: "text", content: "You are a support assistant." },
        ],
      };
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should reject a tool message with neither content nor parts", () => {
      const data = { messages: [{ role: "tool", tool_call_id: "call_1" }] };
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(false);
    });

    it("should reject invalid input format", () => {
      const data = { invalid: "format" };
      expect(detectOpenAIFormat(data, { fieldType: "input" })).toBe(false);
    });

    it("should reject empty arrays", () => {
      expect(detectOpenAIFormat([], { fieldType: "input" })).toBe(false);
    });
  });

  describe("Output formats", () => {
    it("should detect standard OpenAI output format", () => {
      const data = {
        choices: [
          {
            message: { role: "assistant", content: "Hello!" },
            index: 0,
          },
        ],
      };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should detect custom output format", () => {
      const data = {
        text: "This is the answer",
        usage: {
          prompt_tokens: 180,
          completion_tokens: 219,
          total_tokens: 399,
        },
        finish_reason: "stop",
      };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should detect custom output format without optional fields", () => {
      const data = {
        text: "Simple response",
      };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should reject invalid output format", () => {
      const data = { invalid: "format" };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(false);
    });

    it("should reject output format with non-string text", () => {
      const data = {
        text: 123,
        usage: {},
      };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(false);
    });

    it("should detect a conversation logged as output", () => {
      // Shape the Open WebUI Opik filter logs as the span output
      const data = {
        model: "llama3.1:8b",
        chat_id: "c-1",
        messages: [
          { id: "m-1", role: "user", content: "Hi", timestamp: 1 },
          {
            id: "m-2",
            role: "assistant",
            content: "Hello! How can I help?",
            usage: { prompt_eval_count: 10, eval_count: 7 },
          },
        ],
      };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should detect a direct message array logged as output", () => {
      const data = [{ role: "assistant", content: "Hello!" }];
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should reject output messages without a valid role", () => {
      const data = { messages: [{ type: "ai", content: "Hello!" }] };
      expect(detectOpenAIFormat(data, { fieldType: "output" })).toBe(false);
    });
  });

  describe("Edge cases", () => {
    it("should reject null data", () => {
      expect(detectOpenAIFormat(null, { fieldType: "input" })).toBe(false);
    });

    it("should reject undefined data", () => {
      expect(detectOpenAIFormat(undefined, { fieldType: "input" })).toBe(false);
    });

    it("should reject when fieldType is not specified", () => {
      const data = [{ role: "user", content: "Hello" }];
      expect(detectOpenAIFormat(data, {})).toBe(false);
    });

    it("should reject when prettifyConfig is not provided", () => {
      const data = [{ role: "user", content: "Hello" }];
      expect(detectOpenAIFormat(data)).toBe(false);
    });
  });
});
