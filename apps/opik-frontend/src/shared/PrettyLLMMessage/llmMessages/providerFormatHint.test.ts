import { describe, it, expect } from "vitest";
import { getFormatHintForProvider } from "./providerFormatHint";

describe("getFormatHintForProvider", () => {
  it.each([
    ["anthropic", "anthropic"],
    ["anthropic_vertexai", "anthropic"],
    ["bedrock", "bedrock"],
    ["google_ai", "google"],
    ["google_vertexai", "google"],
    ["vertex-ai", "google"],
    ["openai", "openai"],
    ["groq", "openai"],
    ["mistral", "openai"],
    ["openrouter", "openai"],
    ["ollama", "openai"],
    ["azure.ai.openai", "openai"],
    [" OpenAI ", "openai"],
  ])("maps %s to %s", (provider, format) => {
    expect(getFormatHintForProvider(provider)).toBe(format);
  });

  it.each([undefined, null, "", "unknown", "__proto__", 42])(
    "returns no hint for %s",
    (provider) => {
      expect(getFormatHintForProvider(provider)).toBeUndefined();
    },
  );
});
