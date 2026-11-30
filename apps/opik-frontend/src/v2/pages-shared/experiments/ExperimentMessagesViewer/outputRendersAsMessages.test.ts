import { describe, it, expect } from "vitest";
import { outputRendersAsMessages } from "./outputRendersAsMessages";

describe("outputRendersAsMessages", () => {
  describe("unrecognised output", () => {
    it("falls back to the JSON viewer for a structured task result", () => {
      expect(outputRendersAsMessages({ answer: "Yes", score: 1 })).toBe(false);
    });

    it("falls back when output is an object under the output key", () => {
      expect(outputRendersAsMessages({ output: { answer: "Yes" } })).toBe(
        false,
      );
    });

    it("falls back for empty, missing and scalar output", () => {
      expect(outputRendersAsMessages({})).toBe(false);
      expect(outputRendersAsMessages(undefined)).toBe(false);
      expect(outputRendersAsMessages("Yes")).toBe(false);
    });

    it("falls back when a recognised shape maps to no messages", () => {
      expect(outputRendersAsMessages({ output: "" })).toBe(false);
      expect(
        outputRendersAsMessages({ output: "", context: ["policy.md"] }),
      ).toBe(false);
    });
  });

  describe("recognised output", () => {
    it("renders a playground-style output, with or without sibling keys", () => {
      expect(outputRendersAsMessages({ output: "Yes" })).toBe(true);
      expect(
        outputRendersAsMessages({
          output: "Yes, a full refund.",
          context: ["policy.md"],
        }),
      ).toBe(true);
    });

    it("renders a text completion", () => {
      expect(
        outputRendersAsMessages({
          text: "Yes",
          usage: { total_tokens: 3 },
          finish_reason: "stop",
        }),
      ).toBe(true);
    });

    it("renders an OpenAI chat completion", () => {
      expect(
        outputRendersAsMessages({
          id: "chatcmpl-1",
          model: "gpt-4o",
          choices: [
            {
              index: 0,
              message: { role: "assistant", content: "Yes" },
              finish_reason: "stop",
            },
          ],
          usage: { total_tokens: 3 },
        }),
      ).toBe(true);
    });

    it("renders LangGraph messages", () => {
      expect(
        outputRendersAsMessages({
          output: "FINAL ANSWER",
          messages: [{ type: "ai", content: "Looking it up" }],
        }),
      ).toBe(true);
    });

    it("renders LangChain generations", () => {
      expect(
        outputRendersAsMessages({
          generations: [[{ text: "Yes" }]],
          llm_output: { token_usage: { total_tokens: 3 } },
        }),
      ).toBe(true);
    });
  });
});
