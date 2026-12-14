import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import PrettyLLMMessage from "@/shared/PrettyLLMMessage";
import { MessageRole } from "@/shared/PrettyLLMMessage/types";
import { isBackendAttachmentPlaceholder } from "@/lib/images";
import {
  FormatMapper,
  LLMBlockDescriptor,
  LLMMapperResult,
  LLMMessageDescriptor,
} from "../../types";
import { isPlaceholder } from "../../utils";

type AnyRecord = Record<string, unknown>;

const isRecord = (value: unknown): value is AnyRecord => isPlainObject(value);

interface AnthropicUsage {
  input_tokens?: number;
  output_tokens?: number;
  cache_creation_input_tokens?: number | null;
  cache_read_input_tokens?: number | null;
}

const formatJson = (value: unknown): string => {
  if (!isString(value)) return JSON.stringify(value, null, 2);
  try {
    return JSON.stringify(JSON.parse(value), null, 2);
  } catch {
    return value;
  }
};

const textBlock = (text: string, role: MessageRole): LLMBlockDescriptor => ({
  blockType: "text",
  component: PrettyLLMMessage.TextBlock,
  props: { children: text, role, showMoreButton: true },
});

const codeBlock = (code: string, label: string): LLMBlockDescriptor => ({
  blockType: "code",
  component: PrettyLLMMessage.CodeBlock,
  props: { code, label },
});

/**
 * Resolves an image `source` to a URL: a link, a data URL built from base64, or
 * an attachment placeholder the SDK left in place of the base64 data (resolved
 * later by the image block through MediaContext).
 */
const getImageUrl = (source: unknown): string | undefined => {
  if (!isRecord(source)) return undefined;

  if (source.type === "url" && isString(source.url)) return source.url;

  if (source.type === "base64" && isString(source.data) && source.data) {
    const { data } = source;
    if (isPlaceholder(data) || isBackendAttachmentPlaceholder(data)) {
      return data;
    }
    if (data.startsWith("data:")) return data;
    const mediaType = isString(source.media_type)
      ? source.media_type
      : "image/png";
    return `data:${mediaType};base64,${data}`;
  }

  return undefined;
};

/**
 * Content of a tool result: a string, or text and image blocks.
 */
const mapToolResult = (
  block: AnyRecord,
  blocks: LLMBlockDescriptor[],
): void => {
  const label = block.is_error === true ? "Tool error" : "Tool result";
  const { content } = block;

  if (!Array.isArray(content)) {
    blocks.push(codeBlock(isString(content) ? formatJson(content) : "", label));
    return;
  }

  const texts: string[] = [];
  const images: Array<{ url: string; name: string }> = [];
  content.forEach((item, index) => {
    if (!isRecord(item)) return;
    if (item.type === "text" && isString(item.text)) {
      texts.push(item.text);
      return;
    }
    const url = item.type === "image" ? getImageUrl(item.source) : undefined;
    if (url) {
      images.push({
        url,
        name: isPlaceholder(url) ? url : `Image ${index + 1}`,
      });
      return;
    }
    texts.push(formatJson(item));
  });

  blocks.push(codeBlock(formatJson(texts.join("\n")), label));
  if (images.length > 0) {
    blocks.push({
      blockType: "image",
      component: PrettyLLMMessage.ImageBlock,
      props: { images },
    });
  }
};

/**
 * Maps Anthropic content blocks, in order. Consecutive images share one image
 * block. Block types without a dedicated rendering (server tool results,
 * documents, ...) are shown as JSON, so nothing the model sent is hidden.
 */
const mapContent = (
  content: unknown,
  role: MessageRole,
): LLMBlockDescriptor[] => {
  if (isString(content)) return [textBlock(content, role)];
  if (!Array.isArray(content)) return [];

  const blocks: LLMBlockDescriptor[] = [];
  const images: Array<{ url: string; name: string }> = [];

  const flushImages = () => {
    if (images.length === 0) return;
    blocks.push({
      blockType: "image",
      component: PrettyLLMMessage.ImageBlock,
      props: { images: [...images] },
    });
    images.length = 0;
  };

  content.forEach((block, index) => {
    if (!isRecord(block)) return;

    if (block.type === "image") {
      const url = getImageUrl(block.source);
      if (url) {
        images.push({
          url,
          name: isPlaceholder(url) ? url : `Image ${index + 1}`,
        });
        return;
      }
    }

    flushImages();

    switch (block.type) {
      case "text":
        if (isString(block.text)) blocks.push(textBlock(block.text, role));
        return;
      case "thinking":
        if (isString(block.thinking) && block.thinking) {
          blocks.push(codeBlock(block.thinking, "Thinking"));
        }
        return;
      case "redacted_thinking":
        blocks.push(codeBlock("[redacted]", "Redacted thinking"));
        return;
      case "tool_use":
      case "server_tool_use":
      case "mcp_tool_use":
        blocks.push(
          codeBlock(
            formatJson(block.input ?? {}),
            isString(block.name) ? block.name : "Tool call",
          ),
        );
        return;
      case "tool_result":
        mapToolResult(block, blocks);
        return;
      default: {
        const { type } = block;
        blocks.push(
          codeBlock(formatJson(block), isString(type) ? type : "Block"),
        );
      }
    }
  });

  flushImages();
  return blocks;
};

/**
 * A user turn that only returns tool results is shown as a tool message, as
 * the OpenAI format shows its `tool` role messages.
 */
const getRole = (role: unknown, content: unknown): MessageRole => {
  if (
    role === "user" &&
    Array.isArray(content) &&
    content.length > 0 &&
    content.every((block) => isRecord(block) && block.type === "tool_result")
  ) {
    return "tool";
  }
  return role === "assistant" ? "assistant" : "user";
};

const mapSystem = (system: unknown): LLMMessageDescriptor | null => {
  const text = isString(system)
    ? system
    : Array.isArray(system)
      ? system
          .map((block) =>
            isRecord(block) && isString(block.text) ? block.text : "",
          )
          .filter((text) => text.trim() !== "")
          .join("\n\n")
      : "";

  if (!text.trim()) return null;

  return {
    id: "input-system",
    role: "system",
    blocks: [textBlock(text, "system")],
  };
};

const mapInput = (data: AnyRecord): LLMMapperResult => {
  const messages: LLMMessageDescriptor[] = [];

  const system = mapSystem(data.system);
  if (system) messages.push(system);

  if (Array.isArray(data.messages)) {
    data.messages.forEach((msg, index) => {
      if (!isRecord(msg)) return;
      const role = getRole(msg.role, msg.content);
      messages.push({
        id: `input-${index}`,
        role,
        blocks: mapContent(msg.content, role),
      });
    });
  }

  return { messages };
};

const mapUsage = (usage: unknown): LLMMapperResult["usage"] => {
  if (!isRecord(usage)) return undefined;
  const {
    input_tokens,
    output_tokens,
    cache_creation_input_tokens,
    cache_read_input_tokens,
  } = usage as AnthropicUsage;
  if (typeof input_tokens !== "number" && typeof output_tokens !== "number") {
    return undefined;
  }

  // Anthropic reports cached prompt tokens apart from input_tokens
  const promptTokens =
    (input_tokens ?? 0) +
    (cache_creation_input_tokens ?? 0) +
    (cache_read_input_tokens ?? 0);
  const completionTokens = output_tokens ?? 0;

  return {
    prompt_tokens: promptTokens,
    completion_tokens: completionTokens,
    total_tokens: promptTokens + completionTokens,
  };
};

const mapOutput = (data: AnyRecord): LLMMapperResult => {
  const message: LLMMessageDescriptor = {
    id: "output-0",
    role: "assistant",
    blocks: mapContent(data.content, "assistant"),
  };

  if (isString(data.stop_reason)) message.finishReason = data.stop_reason;

  return { messages: [message], usage: mapUsage(data.usage) };
};

export const mapAnthropicMessages: FormatMapper = (data, prettifyConfig) => {
  if (!isRecord(data)) return { messages: [] };

  if (prettifyConfig?.fieldType === "input") return mapInput(data);
  if (prettifyConfig?.fieldType === "output") return mapOutput(data);

  return { messages: [] };
};
