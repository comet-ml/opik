import isArray from "lodash/isArray";
import isNumber from "lodash/isNumber";
import isString from "lodash/isString";
import omit from "lodash/omit";
import { MessageRole } from "@/shared/PrettyLLMMessage/types";
import { FormatMapper, LLMBlockDescriptor, LLMMapperResult } from "../../types";
import {
  byFieldType,
  callBlock,
  codeBlock,
  formatJson,
  inlineDataUrl,
  isJson,
  isRemoteUrl,
  Json,
  mediaBlock,
  onlyToolResults,
  textBlock,
  tokenUsage,
  toMessages,
  Turn,
  withFinishReason,
} from "../blocks";

const imageUrlOf = (source: unknown): string | undefined => {
  if (!isJson(source)) return undefined;
  if (source.type === "base64") {
    return inlineDataUrl(source.data, source.media_type);
  }
  if (source.type === "url" && isRemoteUrl(source.url)) return source.url;
  return undefined;
};

// A tool result is a string or a list of text (and image) blocks.
const toolResultCode = (content: unknown): string => {
  if (
    isArray(content) &&
    content.every((block) => isJson(block) && block.type === "text")
  ) {
    return formatJson(content.map((block) => block.text).join("\n"));
  }
  return formatJson(content ?? "");
};

const mapBlock = (
  block: Json,
  role: MessageRole,
  index: number,
): LLMBlockDescriptor => {
  if (block.type === "text" && isString(block.text)) {
    return textBlock(block.text, role);
  }
  if (block.type === "thinking" && isString(block.thinking)) {
    return textBlock(block.thinking, role);
  }
  const imageUrl =
    block.type === "image" ? imageUrlOf(block.source) : undefined;
  if (imageUrl) return mediaBlock("image", imageUrl, `Image ${index + 1}`);
  if (block.type === "tool_use" || block.type === "server_tool_use") {
    return callBlock(block.name, block.input, "Tool call");
  }
  if (block.type === "tool_result") {
    return codeBlock(toolResultCode(block.content), "Tool result");
  }
  // Anything else is shown as JSON, without inline file data, so nothing the model sent is hidden
  return codeBlock(
    formatJson(omit(block, ["source.data"])),
    isString(block.type) ? block.type : "Block",
  );
};

const mapBlocks = (
  content: unknown,
  role: MessageRole,
): LLMBlockDescriptor[] => {
  if (isString(content)) return [textBlock(content, role)];
  if (!isArray(content)) return [];
  return content.flatMap((block, index) =>
    isJson(block) ? [mapBlock(block, role, index)] : [],
  );
};

const toTurn = (message: Json): Turn => {
  const role = onlyToolResults(
    message.content,
    (block) => isJson(block) && block.type === "tool_result",
  )
    ? "tool"
    : (message.role as MessageRole);
  return { role, blocks: mapBlocks(message.content, role) };
};

const mapInput = (data: Json): LLMMapperResult => ({
  messages: toMessages("input", [
    { role: "system", blocks: mapBlocks(data.system, "system") },
    ...(isArray(data.messages) ? data.messages.filter(isJson) : []).map(toTurn),
  ]),
});

const usageOf = (usage: unknown): LLMMapperResult["usage"] => {
  if (
    !isJson(usage) ||
    (!isNumber(usage.input_tokens) && !isNumber(usage.output_tokens))
  ) {
    return undefined;
  }
  // Anthropic leaves the cached tokens out of input_tokens; the prompt is all of them.
  const tokens = (key: string): number => {
    const value = usage[key];
    return isNumber(value) ? value : 0;
  };
  return tokenUsage(
    tokens("input_tokens") +
      tokens("cache_creation_input_tokens") +
      tokens("cache_read_input_tokens"),
    tokens("output_tokens"),
  );
};

const mapOutput = (data: Json): LLMMapperResult => ({
  messages: toMessages("output", [
    withFinishReason(
      { role: "assistant", blocks: mapBlocks(data.content, "assistant") },
      data.stop_reason,
    ),
  ]),
  usage: usageOf(data.usage),
});

export const mapAnthropicMessages: FormatMapper = byFieldType(
  mapInput,
  mapOutput,
  { messages: [] },
);
