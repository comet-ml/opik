import { describe, it, expect } from "vitest";
import {
  cleanObject,
  safeParseSerializedJson,
  pick,
  outputFromChainValues,
  inputFromChainValues,
  extractCallArgs,
  usageFromLLMResult,
  getMessageContent,
} from "../src/utils";
import { Serialized } from "@langchain/core/load/serializable";
import { AIMessage, ToolMessage } from "@langchain/core/messages";

describe("Utils", () => {
  describe("getMessageContent", () => {
    it("should log tool messages with the tool role, name and tool_call_id", () => {
      const message = new ToolMessage({
        content: "42",
        tool_call_id: "call_1",
        name: "get_weather",
      });

      const result = getMessageContent(message);

      expect(result.role).toBe("tool");
      expect(result.name).toBe("get_weather");
      expect(result.tool_call_id).toBe("call_1");
      expect(result.content).toBe("42");
    });
  });

  describe("cleanObject", () => {
    it("should remove undefined and null values", () => {
      const input = {
        a: "value",
        b: undefined,
        c: null,
        d: 42,
        e: "",
        f: 0,
        g: false,
      };

      const result = cleanObject(input);

      expect(result).toEqual({
        a: "value",
        d: 42,
        e: "",
        f: 0,
        g: false,
      });
    });

    it("should remove empty arrays", () => {
      const input = {
        a: "value",
        b: [],
        c: [1, 2, 3],
      };

      const result = cleanObject(input);

      expect(result).toEqual({
        a: "value",
        c: [1, 2, 3],
      });
    });

    it("should remove empty objects", () => {
      const input = {
        a: "value",
        b: {},
        c: { key: "value" },
      };

      const result = cleanObject(input);

      expect(result).toEqual({
        a: "value",
        c: { key: "value" },
      });
    });
  });

  describe("safeParseSerializedJson", () => {
    it("should parse valid JSON", () => {
      const input = '{"key": "value", "number": 42}';
      const result = safeParseSerializedJson(input);

      expect(result).toEqual({
        key: "value",
        number: 42,
      });
    });

    it("should return wrapped value for invalid JSON", () => {
      const input = "not valid json";
      const result = safeParseSerializedJson(input);

      expect(result).toEqual({
        value: "not valid json",
      });
    });

    it("should handle empty string", () => {
      const input = "";
      const result = safeParseSerializedJson(input);

      expect(result).toEqual({
        value: "",
      });
    });
  });

  describe("pick", () => {
    it("should return first non-null, non-undefined value", () => {
      expect(pick(undefined, null, "valid")).toBe("valid");
      expect(pick(null, "first", "second")).toBe("first");
      expect(pick("immediate")).toBe("immediate");
    });

    it("should return undefined if all values are null/undefined", () => {
      expect(pick(undefined, null, undefined)).toBe(undefined);
    });

    it("should return falsy but defined values", () => {
      expect(pick(undefined, 0)).toBe(0);
      expect(pick(undefined, "")).toBe("");
      expect(pick(undefined, false)).toBe(false);
    });
  });

  describe("outputFromChainValues", () => {
    it("should handle simple string values", () => {
      const result = outputFromChainValues("simple text");
      expect(result).toEqual({ value: "simple text" });
    });

    it("should handle simple object values", () => {
      const input = { key: "value", number: 42 };
      const result = outputFromChainValues(input);
      expect(result).toEqual({
        key: { value: "value" },
        number: { value: 42 },
      });
    });

    it("should handle arrays", () => {
      const input = ["item1", "item2"];
      const result = outputFromChainValues(input);
      expect(result).toEqual({
        values: [{ value: "item1" }, { value: "item2" }],
      });
    });

    it("should handle null and undefined", () => {
      expect(outputFromChainValues(null)).toEqual({});
      expect(outputFromChainValues(undefined)).toEqual({});
    });
  });

  describe("inputFromChainValues", () => {
    it("should handle simple values", () => {
      const result = inputFromChainValues({ query: "test question" });
      expect(result).toEqual({
        query: { value: "test question" },
      });
    });

    it("should handle arrays", () => {
      const input = [{ a: 1 }, { b: 2 }];
      const result = inputFromChainValues(input);
      expect(result).toEqual({
        values: [{ a: { value: 1 } }, { b: { value: 2 } }],
      });
    });
  });

  describe("extractCallArgs", () => {
    it("should extract call arguments with preference order", () => {
      const llm: Serialized = {
        lc: 1,
        type: "not_implemented",
        id: ["test", "TestLLM"],
        name: "TestLLM",
      };

      const invocationParams = {
        model: "gpt-4",
        temperature: 0.7,
        max_tokens: 100,
      };

      const metadata = {
        ls_model_name: "metadata-model",
        ls_temperature: 0.5,
      };

      const result = extractCallArgs(llm, invocationParams, metadata);

      expect(result).toEqual({
        model: "gpt-4", // invocationParams takes precedence
        temperature: 0.7, // invocationParams takes precedence
        max_tokens: 100,
      });
    });

    it("should fall back to metadata when invocation params are missing", () => {
      const llm: Serialized = {
        lc: 1,
        type: "not_implemented",
        id: ["test", "TestLLM"],
        name: "FallbackLLM",
      };

      const invocationParams = {};
      const metadata = {
        ls_model_name: "metadata-model",
        ls_temperature: 0.8,
      };

      const result = extractCallArgs(llm, invocationParams, metadata);

      expect(result).toEqual({
        model: "metadata-model",
        temperature: 0.8,
      });
    });

    it("should return invocation params when no extracted args", () => {
      const llm: Serialized = {
        lc: 1,
        type: "not_implemented",
        id: ["test", "TestLLM"],
      };

      const invocationParams = {
        custom_param: "custom_value",
        another_param: 42,
      };

      const result = extractCallArgs(llm, invocationParams);

      expect(result).toEqual(invocationParams);
    });
  });

  describe("usageFromLLMResult", () => {
    const usageMetadata = {
      input_tokens: 10,
      output_tokens: 4,
      total_tokens: 14,
    };
    const expected = {
      prompt_tokens: 10,
      completion_tokens: 4,
      total_tokens: 14,
    };

    it("should read usage_metadata from the message", () => {
      const generations = [
        [
          {
            text: "Hi",
            message: new AIMessage({
              content: "Hi",
              usage_metadata: usageMetadata,
            }),
          },
        ],
      ];

      expect(usageFromLLMResult(generations, {})).toEqual(expected);
    });

    it("should count usage once when there are several choices", () => {
      const message = () =>
        new AIMessage({ content: "Hi", usage_metadata: usageMetadata });
      const generations = [
        [
          { text: "Hi", message: message() },
          { text: "Hi", message: message() },
        ],
      ];

      expect(usageFromLLMResult(generations)).toEqual(expected);
    });

    it("should keep cached, audio and reasoning tokens as original usage", () => {
      // What ChatOpenAI returns for a call with a cached prompt.
      const generations = [
        [
          {
            text: "Hi",
            message: new AIMessage({
              content: "Hi",
              usage_metadata: {
                input_tokens: 2006,
                output_tokens: 300,
                total_tokens: 2306,
                input_token_details: { audio: 0, cache_read: 1920 },
                output_token_details: { audio: 0, reasoning: 256 },
              },
            }),
          },
        ],
      ];

      expect(usageFromLLMResult(generations)).toEqual({
        prompt_tokens: 2006,
        completion_tokens: 300,
        total_tokens: 2306,
        "original_usage.prompt_tokens": 2006,
        "original_usage.completion_tokens": 300,
        "original_usage.total_tokens": 2306,
        "original_usage.prompt_tokens_details.cached_tokens": 1920,
        "original_usage.cache_read_input_tokens": 1920,
        "original_usage.prompt_tokens_details.audio_tokens": 0,
        "original_usage.completion_tokens_details.reasoning_tokens": 256,
        "original_usage.completion_tokens_details.audio_tokens": 0,
      });
    });

    // What ChatAnthropic returns: LangChain's usage, and Anthropic's own, whose
    // input_tokens never includes the cache.
    const anthropicGenerations = (inputTokens: number) => [
      [
        {
          text: "Hi",
          message: new AIMessage({
            content: "Hi",
            usage_metadata: {
              input_tokens: inputTokens,
              output_tokens: 20,
              total_tokens: inputTokens + 20,
              input_token_details: { cache_creation: 2000, cache_read: 1000 },
            },
            response_metadata: {
              usage: {
                input_tokens: 5000,
                cache_creation_input_tokens: 2000,
                cache_read_input_tokens: 1000,
                output_tokens: 20,
              },
            },
          }),
        },
      ],
    ];
    const anthropicExpected = {
      prompt_tokens: 8000,
      completion_tokens: 20,
      total_tokens: 8020,
      "original_usage.prompt_tokens": 8000,
      "original_usage.completion_tokens": 20,
      "original_usage.total_tokens": 8020,
      "original_usage.prompt_tokens_details.cached_tokens": 1000,
      "original_usage.cache_read_input_tokens": 1000,
      "original_usage.cache_creation_input_tokens": 2000,
    };

    it("should keep cache writes as original usage", () => {
      // @langchain/anthropic 1.2.2 and later count the cache in input_tokens.
      expect(usageFromLLMResult(anthropicGenerations(8000))).toEqual(
        anthropicExpected,
      );
    });

    it("should count the cache in the prompt for older ChatAnthropic versions", () => {
      // Earlier versions leave it out, here with more new input than cache.
      expect(usageFromLLMResult(anthropicGenerations(5000))).toEqual(
        anthropicExpected,
      );
    });

    // What a streamed ChatAnthropic call returns: Anthropic's own usage loses
    // input_tokens, so LangChain's input count can't be checked against it.
    const streamedAnthropicGenerations = (inputTokens: number) => [
      [
        {
          text: "Hi",
          message: new AIMessage({
            content: "Hi",
            usage_metadata: {
              input_tokens: inputTokens,
              output_tokens: 20,
              total_tokens: inputTokens + 20,
              input_token_details: { cache_creation: 0, cache_read: 3000 },
            },
            response_metadata: {
              usage: {
                cache_creation_input_tokens: 0,
                cache_read_input_tokens: 3000,
              },
            },
          }),
        },
      ],
    ];

    it("should not send cache details for a streamed ChatAnthropic call it can't place", () => {
      // 5,000 tokens could be new input alone (before 1.2.2) or include the
      // cache (1.2.2 and later), so only the totals are logged.
      expect(usageFromLLMResult(streamedAnthropicGenerations(5000))).toEqual({
        prompt_tokens: 5000,
        completion_tokens: 20,
        total_tokens: 5020,
      });
    });

    it("should count the cache in the prompt for a streamed ChatAnthropic call with less input than cache", () => {
      // Only versions before 1.2.2 can report less input than cache.
      expect(usageFromLLMResult(streamedAnthropicGenerations(50))).toEqual({
        prompt_tokens: 3050,
        completion_tokens: 20,
        total_tokens: 3070,
        "original_usage.prompt_tokens": 3050,
        "original_usage.completion_tokens": 20,
        "original_usage.total_tokens": 3070,
        "original_usage.prompt_tokens_details.cached_tokens": 3000,
        "original_usage.cache_read_input_tokens": 3000,
        "original_usage.cache_creation_input_tokens": 0,
      });
    });

    it("should read tokenUsage from llmOutput", () => {
      expect(
        usageFromLLMResult([[{ text: "Hi" }]], {
          tokenUsage: { promptTokens: 10, completionTokens: 4, totalTokens: 14 },
        })
      ).toEqual(expected);
    });

    it("should read estimatedTokenUsage from llmOutput", () => {
      expect(
        usageFromLLMResult([[{ text: "Hi" }]], {
          estimatedTokenUsage: {
            promptTokens: 10,
            completionTokens: 4,
            totalTokens: 14,
          },
        })
      ).toEqual(expected);
    });

    it("should return no usage when there is none", () => {
      expect(usageFromLLMResult([[{ text: "Hi" }]], {})).toEqual({});
    });
  });
});
