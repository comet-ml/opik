import { describe, it, expect } from "vitest";
import { detectBedrockFormat } from "./detector";

describe("detectBedrockFormat", () => {
  describe("Input formats", () => {
    it("should detect a Converse request", () => {
      const data = {
        system: [{ text: "You are a helpful assistant." }],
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
                  content: [{ json: { forecast: "rain" } }],
                },
              },
            ],
          },
        ],
      };
      expect(detectBedrockFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should detect a text-only Converse request", () => {
      const data = {
        messages: [{ role: "user", content: [{ text: "Hello" }] }],
      };
      expect(detectBedrockFormat(data, { fieldType: "input" })).toBe(true);
    });

    it("should not detect OpenAI or Anthropic requests", () => {
      expect(
        detectBedrockFormat(
          { messages: [{ role: "user", content: "Hello" }] },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(
        detectBedrockFormat(
          {
            messages: [
              { role: "user", content: [{ type: "text", text: "Hello" }] },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(
        detectBedrockFormat(
          {
            messages: [
              {
                role: "user",
                parts: [{ type: "text", content: "Hello" }],
              },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(false);
    });
  });

  describe("Output formats", () => {
    it("should detect the output the Opik SDK logs", () => {
      const data = {
        output: {
          message: { role: "assistant", content: [{ text: "Hello!" }] },
        },
      };
      expect(detectBedrockFormat(data, { fieldType: "output" })).toBe(true);
    });

    it("should not detect other outputs", () => {
      expect(
        detectBedrockFormat({ output: "Hello" }, { fieldType: "output" }),
      ).toBe(false);
      expect(
        detectBedrockFormat(
          { output: { message: { role: "assistant", content: "Hi" } } },
          { fieldType: "output" },
        ),
      ).toBe(false);
    });
  });
});
