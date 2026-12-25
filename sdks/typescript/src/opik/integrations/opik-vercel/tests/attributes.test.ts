import { getSpanUsage } from "../src/attributes";

describe("getSpanUsage", () => {
  it("keeps the cache tokens of an AI SDK 6 model call", () => {
    expect(
      getSpanUsage({
        "ai.usage.promptTokens": 1000,
        "ai.usage.completionTokens": 50,
        "ai.usage.inputTokenDetails.cacheReadTokens": 880,
        "ai.usage.inputTokenDetails.cacheWriteTokens": 20,
      })
    ).toEqual({
      prompt_tokens: 1000,
      completion_tokens: 50,
      total_tokens: 1050,
      "original_usage.cache_read_input_tokens": 880,
      "original_usage.cache_creation_input_tokens": 20,
    });

    expect(
      getSpanUsage({
        "ai.usage.inputTokens": 1000,
        "ai.usage.cachedInputTokens": 880,
        "gen_ai.usage.input_tokens": 1000,
        "gen_ai.usage.output_tokens": 50,
      })
    ).toMatchObject({ "original_usage.cache_read_input_tokens": 880 });
  });
});
