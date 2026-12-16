import isArray from "lodash/isArray";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import { FormatDetector } from "../../types";

// Block types no other format uses. A plain text conversation reads the same in the OpenAI format, so only these
// (or a top-level system prompt) claim a request as Anthropic.
const ANTHROPIC_ONLY_BLOCK_TYPES = [
  "tool_use",
  "tool_result",
  "thinking",
  "redacted_thinking",
  "document",
  "server_tool_use",
  "web_search_tool_result",
];

// Block types a Messages API response carries.
const ANTHROPIC_RESPONSE_BLOCK_TYPES = [
  "text",
  "thinking",
  "redacted_thinking",
  "tool_use",
  "server_tool_use",
  "web_search_tool_result",
];

// Fields and block types only the OpenAI format has: a request carrying them is OpenAI even with a top-level system.
const OPENAI_ONLY_MESSAGE_FIELDS = [
  "tool_calls",
  "function_call",
  "tool_call_id",
];
const OPENAI_ONLY_BLOCK_TYPES = ["image_url", "input_audio", "file", "refusal"];

type Block = Record<string, unknown>;

const isBlockList = (value: unknown): value is Block[] =>
  isArray(value) &&
  value.length > 0 &&
  value.every((block) => isPlainObject(block) && isString(block.type));

const isAnthropicMessage = (message: unknown): boolean => {
  if (!isPlainObject(message)) return false;
  const m = message as Record<string, unknown>;
  return (
    (m.role === "user" || m.role === "assistant") &&
    (isString(m.content) || isBlockList(m.content)) &&
    !OPENAI_ONLY_MESSAGE_FIELDS.some((field) => field in m) &&
    !(
      isBlockList(m.content) &&
      m.content.some((block) =>
        OPENAI_ONLY_BLOCK_TYPES.includes(block.type as string),
      )
    )
  );
};

const isAnthropicOnlyBlock = (block: Block): boolean =>
  ANTHROPIC_ONLY_BLOCK_TYPES.includes(block.type as string) ||
  (block.type === "image" && isPlainObject(block.source));

const hasSystemPrompt = (system: unknown): boolean =>
  isString(system) ||
  (isBlockList(system) && system.every((block) => block.type === "text"));

export const hasAnthropicInputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const d = data as Record<string, unknown>;
  if (!isArray(d.messages) || d.messages.length === 0) return false;
  if (!d.messages.every(isAnthropicMessage)) return false;

  return (
    hasSystemPrompt(d.system) ||
    d.messages.some(
      (m) => isBlockList(m.content) && m.content.some(isAnthropicOnlyBlock),
    )
  );
};

export const hasAnthropicOutputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const d = data as Record<string, unknown>;
  if (d.role !== undefined && d.role !== "assistant") return false;

  return (
    isBlockList(d.content) &&
    d.content.every((block) =>
      ANTHROPIC_RESPONSE_BLOCK_TYPES.includes(block.type as string),
    )
  );
};

/**
 * Detects Anthropic Messages API requests (`messages` with content blocks, a top-level `system`) and responses
 * (`content` blocks, as the Opik SDK logs them, or the whole message).
 */
export const detectAnthropicFormat: FormatDetector = (data, prettifyConfig) => {
  if (prettifyConfig?.fieldType === "input") {
    return hasAnthropicInputFormat(data);
  }
  if (prettifyConfig?.fieldType === "output") {
    return hasAnthropicOutputFormat(data);
  }
  return false;
};
