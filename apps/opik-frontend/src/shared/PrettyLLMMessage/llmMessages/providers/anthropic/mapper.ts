import isArray from "lodash/isArray";
import isNumber from "lodash/isNumber";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import omit from "lodash/omit";
import { MessageRole } from "@/shared/PrettyLLMMessage/types";
import {
  FormatMapper,
  LLMBlockDescriptor,
  LLMMapperResult,
  LLMMessageDescriptor,
} from "../../types";
import {
  codeBlock,
  formatJson,
  inlineDataUrl,
  isRemoteUrl,
  mediaBlock,
  textBlock,
} from "../blocks";

type Block = Record<string, unknown>;

interface AnthropicUsage {
  input_tokens?: number;
  output_tokens?: number;
  cache_creation_input_tokens?: number;
  cache_read_input_tokens?: number;
}

const imageUrlOf = (source: unknown): string | undefined => {
  if (!isPlainObject(source)) return undefined;
  const s = source as Record<string, unknown>;
  if (s.type === "base64") return inlineDataUrl(s.data, s.media_type);
  if (s.type === "url" && isRemoteUrl(s.url)) return s.url;
  return undefined;
};

// A tool result is a string or a list of text (and image) blocks.
const toolResultCode = (content: unknown): string => {
  if (isString(content)) return formatJson(content);
  if (
    isArray(content) &&
    content.every((block) => isPlainObject(block) && block.type === "text")
  ) {
    return formatJson(content.map((block) => block.text).join("\n"));
  }
  return formatJson(content ?? "");
};

const mapBlocks = (
  content: unknown,
  role: MessageRole,
): LLMBlockDescriptor[] => {
  if (isString(content)) return [textBlock(content, role)];
  if (!isArray(content)) return [];

  const blocks: LLMBlockDescriptor[] = [];
  content.forEach((value, index) => {
    if (!isPlainObject(value)) return;
    const block = value as Block;
    const imageUrl =
      block.type === "image" ? imageUrlOf(block.source) : undefined;

    if (block.type === "text" && isString(block.text)) {
      blocks.push(textBlock(block.text, role));
    } else if (block.type === "thinking" && isString(block.thinking)) {
      blocks.push(textBlock(block.thinking, role));
    } else if (imageUrl) {
      blocks.push(mediaBlock("image", imageUrl, `Image ${index + 1}`));
    } else if (block.type === "tool_use" || block.type === "server_tool_use") {
      blocks.push(
        codeBlock(
          formatJson(block.input ?? {}),
          isString(block.name) ? block.name : "Tool call",
        ),
      );
    } else if (block.type === "tool_result") {
      blocks.push(codeBlock(toolResultCode(block.content), "Tool result"));
    } else {
      // Anything else is shown as JSON, without inline file data, so nothing the model sent is hidden
      blocks.push(
        codeBlock(
          formatJson(omit(block, ["source.data"])),
          isString(block.type) ? block.type : "Block",
        ),
      );
    }
  });
  return blocks;
};

// A user turn that only returns tool results reads as a tool message.
const roleOf = (message: Record<string, unknown>): MessageRole =>
  isArray(message.content) &&
  message.content.length > 0 &&
  message.content.every(
    (block) => isPlainObject(block) && block.type === "tool_result",
  )
    ? "tool"
    : (message.role as MessageRole);

const mapInput = (
  data: Record<string, unknown>,
  prefix: string,
): LLMMapperResult => {
  const messages: LLMMessageDescriptor[] = [];
  const systemBlocks = mapBlocks(data.system, "system");
  if (systemBlocks.length > 0) {
    messages.push({
      id: `${prefix}-${messages.length}`,
      role: "system",
      blocks: systemBlocks,
    });
  }

  (isArray(data.messages) ? data.messages : []).forEach((value) => {
    if (!isPlainObject(value)) return;
    const message = value as Record<string, unknown>;
    const role = roleOf(message);
    messages.push({
      id: `${prefix}-${messages.length}`,
      role,
      blocks: mapBlocks(message.content, role),
    });
  });
  return { messages };
};

const usageOf = (usage: unknown): LLMMapperResult["usage"] | undefined => {
  if (!isPlainObject(usage)) return undefined;
  const u = usage as AnthropicUsage;
  if (!isNumber(u.input_tokens) && !isNumber(u.output_tokens)) {
    return undefined;
  }
  // Anthropic leaves the cached tokens out of input_tokens; the prompt is all of them.
  const prompt =
    (u.input_tokens ?? 0) +
    (u.cache_creation_input_tokens ?? 0) +
    (u.cache_read_input_tokens ?? 0);
  const completion = u.output_tokens ?? 0;
  return {
    prompt_tokens: prompt,
    completion_tokens: completion,
    total_tokens: prompt + completion,
  };
};

const mapOutput = (data: Record<string, unknown>): LLMMapperResult => {
  const message: LLMMessageDescriptor = {
    id: "output-0",
    role: "assistant",
    blocks: mapBlocks(data.content, "assistant"),
  };
  if (isString(data.stop_reason)) {
    message.finishReason = data.stop_reason;
  }
  return { messages: [message], usage: usageOf(data.usage) };
};

export const mapAnthropicMessages: FormatMapper = (data, prettifyConfig) => {
  if (!isPlainObject(data)) return { messages: [] };
  const d = data as Record<string, unknown>;

  if (prettifyConfig?.fieldType === "input") return mapInput(d, "input");
  if (prettifyConfig?.fieldType === "output") return mapOutput(d);
  return { messages: [] };
};
