import { describe, it, expect } from "vitest";
import {
  getHiddenOutputKeys,
  outputRendersAsMessages,
} from "./outputRendersAsMessages";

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

describe("getHiddenOutputKeys", () => {
  it("returns nothing when the output does not render as messages", () => {
    expect(getHiddenOutputKeys({ answer: "Yes", score: 1 })).toEqual([]);
    expect(getHiddenOutputKeys(undefined)).toEqual([]);
  });

  it("does not report the envelope metadata of an OpenAI chat completion", () => {
    expect(
      getHiddenOutputKeys({
        id: "chatcmpl-1",
        object: "chat.completion",
        created: 1,
        model: "gpt-4o",
        system_fingerprint: "fp",
        choices: [
          {
            index: 0,
            message: { role: "assistant", content: "Yes" },
            finish_reason: "stop",
          },
        ],
        usage: { total_tokens: 3 },
      }),
    ).toEqual([]);
  });

  it("reports extra keys beside a chat completion", () => {
    expect(
      getHiddenOutputKeys({
        id: "chatcmpl-1",
        choices: [{ index: 0, message: { role: "assistant", content: "Yes" } }],
        context: ["policy.md"],
      }),
    ).toEqual(["context"]);
  });

  it("reports nothing for a bare message array, not its indices", () => {
    const output = [
      { role: "assistant", content: "Yes" },
      { role: "assistant", content: "More" },
    ];
    expect(outputRendersAsMessages(output)).toBe(true);
    expect(getHiddenOutputKeys(output)).toEqual([]);
  });

  it.each([
    [
      "an Anthropic message",
      {
        id: "msg_01",
        type: "message",
        role: "assistant",
        model: "claude-sonnet-4-5",
        content: [{ type: "text", text: "Yes" }],
        stop_reason: "end_turn",
        stop_sequence: null,
        usage: { input_tokens: 10, output_tokens: 1 },
        context: ["policy.md"],
      },
    ],
    [
      "a Gemini response",
      {
        candidates: [
          {
            content: { role: "model", parts: [{ text: "Yes" }] },
            finish_reason: "STOP",
          },
        ],
        usage_metadata: { total_token_count: 3 },
        model_version: "gemini-2.5-flash",
        response_id: "r1",
        context: ["policy.md"],
      },
    ],
    [
      "a Bedrock Converse response",
      {
        output: { message: { role: "assistant", content: [{ text: "Yes" }] } },
        stopReason: "end_turn",
        usage: { inputTokens: 10, outputTokens: 1, totalTokens: 11 },
        metrics: { latencyMs: 300 },
        context: ["policy.md"],
      },
    ],
  ])(
    "reports only the extra keys beside %s",
    (_, output: Record<string, unknown>) => {
      expect(outputRendersAsMessages(output)).toBe(true);
      expect(getHiddenOutputKeys(output)).toEqual(["context"]);
    },
  );

  it("reports the keys beside a playground-style output", () => {
    expect(
      getHiddenOutputKeys({ output: "Yes", context: ["policy.md"] }),
    ).toEqual(["context"]);
  });

  it("reports LangGraph's final output beside its messages", () => {
    expect(
      getHiddenOutputKeys({
        output: "FINAL ANSWER",
        messages: [{ type: "ai", content: "Looking it up" }],
      }),
    ).toEqual(["output"]);
  });

  it("reports LangChain llm_output only when it holds more than token usage", () => {
    expect(
      getHiddenOutputKeys({
        generations: [[{ text: "Yes" }]],
        llm_output: { token_usage: { total_tokens: 3 } },
      }),
    ).toEqual([]);
    expect(
      getHiddenOutputKeys({
        generations: [[{ text: "Yes" }]],
        llm_output: { token_usage: {}, model_name: "gpt-4o" },
      }),
    ).toEqual(["llm_output"]);
  });
});
