import { beforeEach, describe, expect, it, vi } from "vitest";

import { LLMPromptConfigsType, PROVIDER_MODEL_TYPE } from "@/types/providers";
import createLogPlaygroundProcessor, {
  LogQueueParams,
} from "./createLogPlaygroundProcessor";

const { post } = vi.hoisted(() => ({ post: vi.fn() }));

vi.mock("@/api/api", () => ({
  default: { post },
  SPANS_REST_ENDPOINT: "/v1/private/spans/",
  TRACES_REST_ENDPOINT: "/v1/private/traces/",
}));

const runWith = (usage: LogQueueParams["usage"]): LogQueueParams =>
  ({
    promptId: "prompt-1",
    datasetName: null,
    model: PROVIDER_MODEL_TYPE.GPT_4O,
    provider: "openai",
    providerMessages: [],
    configs: {} as LLMPromptConfigsType,
    selectedRuleIds: null,
    result: "Hi",
    startTime: "2026-12-17T10:00:00Z",
    endTime: "2026-12-17T10:00:01Z",
    usage,
    choices: null,
    finishReason: "stop",
    providerError: null,
    opikError: null,
    pythonProxyError: null,
    errorStatus: null,
    actualModel: null,
    actualProvider: null,
  }) as LogQueueParams;

const loggedSpanUsage = async (usage: LogQueueParams["usage"]) => {
  const processor = createLogPlaygroundProcessor({
    onError: vi.fn(),
    onCreateTraces: vi.fn(),
  });
  processor.log(runWith(usage));
  processor.finishLogging();
  await vi.waitFor(() => expect(post).toHaveBeenCalledTimes(2));
  const [, body] = post.mock.calls.find(([url]) =>
    String(url).includes("spans"),
  )!;
  return body.spans[0].usage;
};

describe("createLogPlaygroundProcessor", () => {
  beforeEach(() => {
    post.mockReset().mockResolvedValue({});
  });

  it("logs the provider's usage as the SDK does, keeping its cached and reasoning tokens", async () => {
    const usage = await loggedSpanUsage({
      prompt_tokens: 1000,
      completion_tokens: 100,
      total_tokens: 1100,
      prompt_tokens_details: { cached_tokens: 200, audio_tokens: 0 },
      completion_tokens_details: { reasoning_tokens: 40 },
    });

    expect(usage).toEqual({
      prompt_tokens: 1000,
      completion_tokens: 100,
      total_tokens: 1100,
      "original_usage.prompt_tokens": 1000,
      "original_usage.completion_tokens": 100,
      "original_usage.total_tokens": 1100,
      "original_usage.prompt_tokens_details.cached_tokens": 200,
      "original_usage.prompt_tokens_details.audio_tokens": 0,
      "original_usage.completion_tokens_details.reasoning_tokens": 40,
    });
  });

  it("leaves out what isn't a count, such as a gateway's cost in dollars", async () => {
    const usage = await loggedSpanUsage({
      prompt_tokens: 10,
      completion_tokens: 5,
      total_tokens: 15,
      cost: 0.00012,
      is_byok: false as unknown as number,
    });

    expect(usage).toEqual({
      prompt_tokens: 10,
      completion_tokens: 5,
      total_tokens: 15,
      "original_usage.prompt_tokens": 10,
      "original_usage.completion_tokens": 5,
      "original_usage.total_tokens": 15,
    });
  });

  it("logs no usage when the run has none", async () => {
    expect(await loggedSpanUsage(null)).toBeUndefined();
  });
});
