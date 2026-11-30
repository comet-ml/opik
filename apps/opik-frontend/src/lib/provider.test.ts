import { describe, expect, it } from "vitest";
import {
  bedrockUrlForApi,
  getProviderDisplayName,
  getProviderTypeLabel,
  normalizeBedrockApi,
} from "@/lib/provider";
import {
  BedrockApi,
  OpenRouterRegion,
  PROVIDER_TYPE,
  ProviderObject,
} from "@/types/providers";

describe("bedrockUrlForApi", () => {
  it.each<[string, BedrockApi, string]>([
    [
      "https://bedrock-runtime.eu-west-1.amazonaws.com/openai/v1",
      "anthropic_messages",
      "https://bedrock-runtime.eu-west-1.amazonaws.com/anthropic",
    ],
    [
      "https://bedrock-runtime.eu-west-1.amazonaws.com/anthropic/",
      "converse",
      "https://bedrock-runtime.eu-west-1.amazonaws.com",
    ],
    [
      "https://bedrock-runtime.eu-west-1.amazonaws.com",
      "chat_completions",
      "https://bedrock-runtime.eu-west-1.amazonaws.com/openai/v1",
    ],
    [
      "https://bedrock-runtime-fips.us-east-1.amazonaws.com/openai/v1",
      "anthropic_messages",
      "https://bedrock-runtime-fips.us-east-1.amazonaws.com/anthropic",
    ],
    [
      "https://vpce-0abc.bedrock-runtime.eu-west-1.vpce.amazonaws.com/openai/v1",
      "converse",
      "https://vpce-0abc.bedrock-runtime.eu-west-1.vpce.amazonaws.com",
    ],
    [
      "https://bedrock-runtime.cn-north-1.amazonaws.com.cn/openai/v1",
      "anthropic_messages",
      "https://bedrock-runtime.cn-north-1.amazonaws.com.cn/anthropic",
    ],
    [
      "https://bedrock-runtime.eu-west-1.amazonaws.com/anthropic?team=evals",
      "chat_completions",
      "https://bedrock-runtime.eu-west-1.amazonaws.com/openai/v1?team=evals",
    ],
  ])("moves %s to the path of %s", (url, api, expected) => {
    expect(bedrockUrlForApi(url, api)).toBe(expected);
  });

  it.each([
    "https://bedrock-mantle.eu-west-1.api.aws/anthropic/v1/messages",
    "https://llm-gateway.example.com/bedrock/openai/v1",
    "https://bedrock-runtime.proxy.example.com/tenant/openai/v1",
    "not a url",
  ])("keeps %s as typed", (url) => {
    expect(bedrockUrlForApi(url, "converse")).toBe(url);
  });
});

describe("normalizeBedrockApi", () => {
  it.each([
    ["converse", "converse"],
    [" Converse ", "converse"],
    ["ANTHROPIC_MESSAGES", "anthropic_messages"],
    ["unknown", "chat_completions"],
    ["", "chat_completions"],
    [undefined, "chat_completions"],
    [null, "chat_completions"],
  ])("reads %j as %s, as the backend does", (stored, expected) => {
    expect(normalizeBedrockApi(stored)).toBe(expected);
  });
});

describe("getProviderTypeLabel", () => {
  it.each<[OpenRouterRegion | undefined, string]>([
    ["eu", "OpenRouter (EU)"],
    ["us", "OpenRouter (US)"],
    ["global", "OpenRouter"],
    ["unknown", "OpenRouter"],
    [undefined, "OpenRouter"],
  ])("names OpenRouter on the %s region %s", (region, label) => {
    expect(getProviderTypeLabel(PROVIDER_TYPE.OPEN_ROUTER, region)).toBe(label);
  });

  it("adds no region to other providers", () => {
    expect(getProviderTypeLabel(PROVIDER_TYPE.OPEN_AI, "eu")).toBe("OpenAI");
  });
});

describe("getProviderDisplayName", () => {
  const providerKey = (provider: PROVIDER_TYPE, provider_name?: string) =>
    ({ provider, provider_name }) as ProviderObject;

  it("names a configured OpenRouter key with its region", () => {
    expect(
      getProviderDisplayName(providerKey(PROVIDER_TYPE.OPEN_ROUTER), "eu"),
    ).toBe("OpenRouter (EU)");
  });

  it("keeps a custom provider's own name", () => {
    expect(
      getProviderDisplayName(
        providerKey(PROVIDER_TYPE.CUSTOM, "my-gateway"),
        "eu",
      ),
    ).toBe("my-gateway");
  });
});
