import isPlainObject from "lodash/isPlainObject";
import { FormatDetector } from "../../types";

type AnyRecord = Record<string, unknown>;

const isRecord = (value: unknown): value is AnyRecord => isPlainObject(value);

const ANTHROPIC_ROLES = ["user", "assistant"];

/**
 * Content block types of the Anthropic Messages API. Any other type means the
 * payload is not an Anthropic one (for example OpenAI's "image_url").
 */
const ANTHROPIC_BLOCK_TYPES = [
  "text",
  "image",
  "document",
  "tool_use",
  "tool_result",
  "thinking",
  "redacted_thinking",
  "server_tool_use",
  "web_search_tool_result",
  "web_fetch_tool_result",
  "code_execution_tool_result",
  "bash_code_execution_tool_result",
  "text_editor_code_execution_tool_result",
  "mcp_tool_use",
  "mcp_tool_result",
  "container_upload",
  "search_result",
];

export const isAnthropicBlock = (block: unknown): block is AnyRecord =>
  isRecord(block) &&
  typeof block.type === "string" &&
  ANTHROPIC_BLOCK_TYPES.includes(block.type);

/**
 * True for blocks that only the Anthropic API produces, so that a payload with
 * one of them can be claimed even without a provider hint.
 */
const isDistinctiveAnthropicBlock = (block: AnyRecord): boolean => {
  switch (block.type) {
    case "tool_use":
    case "server_tool_use":
    case "mcp_tool_use":
      return typeof block.name === "string" && "input" in block;
    case "tool_result":
    case "mcp_tool_result":
      return typeof block.tool_use_id === "string";
    case "thinking":
      return typeof block.thinking === "string";
    case "redacted_thinking":
      return typeof block.data === "string";
    case "image":
    case "document":
      return isRecord(block.source);
    case "text":
      return false;
    default:
      // Server tool results (web search, code execution, ...)
      return typeof block.tool_use_id === "string";
  }
};

const isAnthropicContent = (content: unknown): boolean =>
  typeof content === "string" ||
  (Array.isArray(content) && content.every(isAnthropicBlock));

const isAnthropicMessage = (msg: unknown): msg is AnyRecord =>
  isRecord(msg) &&
  typeof msg.role === "string" &&
  ANTHROPIC_ROLES.includes(msg.role) &&
  isAnthropicContent(msg.content) &&
  // OpenAI-only message fields
  !("tool_calls" in msg) &&
  !("tool_call_id" in msg) &&
  !("parts" in msg);

const hasDistinctiveBlock = (content: unknown): boolean =>
  Array.isArray(content) &&
  content.some(
    (block) => isAnthropicBlock(block) && isDistinctiveAnthropicBlock(block),
  );

const isAnthropicSystem = (system: unknown): boolean =>
  typeof system === "string" ||
  (Array.isArray(system) &&
    system.every((block) => isRecord(block) && block.type === "text"));

/**
 * Input: the `messages.create` arguments, `{ system?, messages, tools? }`.
 */
const detectInput = (data: unknown, hinted: boolean): boolean => {
  if (!isRecord(data)) return false;
  const { messages, system } = data;

  if (!Array.isArray(messages) || messages.length === 0) return false;
  if (!messages.every(isAnthropicMessage)) return false;
  if (system !== undefined && !isAnthropicSystem(system)) return false;

  if (hinted) return true;

  return (
    system !== undefined ||
    messages.some((msg) => hasDistinctiveBlock((msg as AnyRecord).content))
  );
};

/**
 * Output: a Message, either complete (`{ type: "message", role, content,
 * stop_reason, usage }`) or reduced to `{ content }` as the Opik Python SDK
 * logs it (the other fields go to the span's metadata).
 */
const detectOutput = (data: unknown, hinted: boolean): boolean => {
  if (!isRecord(data)) return false;
  const { content } = data;

  if (!Array.isArray(content) || !content.every(isAnthropicBlock)) {
    return false;
  }
  if (data.role !== undefined && data.role !== "assistant") return false;
  if ("choices" in data || "messages" in data) return false;

  if (hinted) return true;

  // `{ content: [{ type: "text", text }] }` alone is also how MCP tool results
  // look, so without a hint ask for something only a Message has.
  return (
    data.type === "message" ||
    typeof data.stop_reason === "string" ||
    hasDistinctiveBlock(content)
  );
};

export const detectAnthropicFormat: FormatDetector = (data, prettifyConfig) => {
  if (!data) return false;

  const hinted = prettifyConfig?.formatHint === "anthropic";

  if (prettifyConfig?.fieldType === "input") return detectInput(data, hinted);
  if (prettifyConfig?.fieldType === "output") {
    return detectOutput(data, hinted);
  }

  return false;
};
