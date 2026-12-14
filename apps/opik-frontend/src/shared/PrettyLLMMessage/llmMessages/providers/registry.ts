import { LLMMessageFormat, LLMMessageFormatImplementation } from "../types";
import { openaiFormat } from "./openai";
import { langchainFormat } from "./langchain";
import { playgroundFormat } from "./playground";
import { anthropicFormat } from "./anthropic";

const FORMAT_REGISTRY: Record<
  LLMMessageFormat,
  LLMMessageFormatImplementation | null
> = {
  // Before openai: without a provider hint the Anthropic detector only claims
  // payloads with blocks or fields that OpenAI messages never have.
  anthropic: anthropicFormat,
  openai: openaiFormat,
  langchain: langchainFormat,
  google: null,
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
