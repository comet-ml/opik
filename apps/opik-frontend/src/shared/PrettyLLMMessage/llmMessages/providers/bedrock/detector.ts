import isArray from "lodash/isArray";
import isPlainObject from "lodash/isPlainObject";
import { FormatDetector } from "../../types";

// Converse content blocks carry no `type`: the single key names the block.
const BEDROCK_BLOCK_KEYS = [
  "text",
  "image",
  "document",
  "video",
  "toolUse",
  "toolResult",
  "guardContent",
  "reasoningContent",
  "cachePoint",
  "citationsContent",
];

const isBedrockBlock = (block: unknown): boolean => {
  if (!isPlainObject(block)) return false;
  const keys = Object.keys(block as object);
  return (
    keys.length > 0 &&
    !keys.includes("type") &&
    keys.every((key) => BEDROCK_BLOCK_KEYS.includes(key))
  );
};

export const isBedrockMessage = (message: unknown): boolean => {
  if (!isPlainObject(message)) return false;
  const m = message as Record<string, unknown>;
  return (
    (m.role === "user" || m.role === "assistant") &&
    isArray(m.content) &&
    m.content.length > 0 &&
    m.content.every(isBedrockBlock)
  );
};

export const hasBedrockInputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const messages = (data as Record<string, unknown>).messages;
  return (
    isArray(messages) && messages.length > 0 && messages.every(isBedrockMessage)
  );
};

export const hasBedrockOutputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const output = (data as Record<string, unknown>).output;
  return (
    isPlainObject(output) &&
    isBedrockMessage((output as Record<string, unknown>).message)
  );
};

/**
 * Detects Bedrock Converse requests (`messages` with untyped content blocks) and responses (`output.message`).
 */
export const detectBedrockFormat: FormatDetector = (data, prettifyConfig) => {
  if (prettifyConfig?.fieldType === "input") {
    return hasBedrockInputFormat(data);
  }
  if (prettifyConfig?.fieldType === "output") {
    return hasBedrockOutputFormat(data);
  }
  return false;
};
