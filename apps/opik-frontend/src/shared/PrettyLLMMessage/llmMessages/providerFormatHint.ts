import isString from "lodash/isString";
import { LLMMessageFormat } from "./types";

/**
 * Span providers whose native API uses the given message format. The provider only names the
 * API that was called, not how the payload was logged: LangChain's ChatAnthropic and LiteLLM
 * also record "anthropic" but log LangChain or OpenAI messages. So the result is a preference,
 * tried first, and detection still falls back to every other format.
 */
const PROVIDER_FORMATS: Array<[LLMMessageFormat, string[]]> = [
  [
    "anthropic",
    ["anthropic", "anthropic_vertexai", "anthropic_bedrock", "claude"],
  ],
  ["bedrock", ["bedrock"]],
  [
    "google",
    ["google_ai", "google_vertexai", "gemini", "vertex_ai", "vertexai"],
  ],
  [
    "openai",
    [
      "openai",
      "azure",
      "azure_openai",
      "azure.ai.openai",
      "groq",
      "mistral",
      "mistralai",
      "deepseek",
      "xai",
      "x_ai",
      "openrouter",
      "together",
      "together_ai",
      "fireworks",
      "fireworks_ai",
      "perplexity",
      "ollama",
      "vllm",
      "moonshot",
    ],
  ],
];

const FORMAT_BY_PROVIDER = new Map<string, LLMMessageFormat>(
  PROVIDER_FORMATS.flatMap(([format, providers]) =>
    providers.map((provider): [string, LLMMessageFormat] => [provider, format]),
  ),
);

/**
 * Returns the message format to try first for a span's provider, or undefined when the
 * provider is missing or unknown (then detection uses the registry order).
 */
export const getFormatHintForProvider = (
  provider: unknown,
): LLMMessageFormat | undefined => {
  if (!isString(provider)) return undefined;
  const normalized = provider.trim().toLowerCase().replace(/-/g, "_");
  return FORMAT_BY_PROVIDER.get(normalized);
};
