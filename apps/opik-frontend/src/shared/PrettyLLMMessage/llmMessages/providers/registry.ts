import { LLMMessageFormat, LLMMessageFormatImplementation } from "../types";
import { openaiFormat } from "./openai";
import { langchainFormat } from "./langchain";
import { playgroundFormat } from "./playground";
import { anthropicFormat } from "./anthropic";
import { bedrockFormat } from "./bedrock";
import { googleFormat } from "./google";

// Auto-detection tries the formats in this order. Anthropic and Bedrock requests also carry `messages` with roles,
// which the OpenAI detector accepts, so they are tried first; their detectors only claim shapes OpenAI doesn't use.
const FORMAT_REGISTRY: Record<
  LLMMessageFormat,
  LLMMessageFormatImplementation | null
> = {
  anthropic: anthropicFormat,
  bedrock: bedrockFormat,
  openai: openaiFormat,
  langchain: langchainFormat,
  google: googleFormat,
  playground: playgroundFormat,
};

export const getFormat = (
  format: LLMMessageFormat,
): LLMMessageFormatImplementation | null => {
  // Guard against inherited keys such as "__proto__" or "constructor"
  if (!Object.prototype.hasOwnProperty.call(FORMAT_REGISTRY, format)) {
    return null;
  }
  return FORMAT_REGISTRY[format] || null;
};

export const getAllFormats = (): LLMMessageFormatImplementation[] => {
  return Object.values(FORMAT_REGISTRY).filter(
    (p): p is LLMMessageFormatImplementation => p !== null,
  );
};
