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
  MediaKind,
  mediaBlock,
  textBlock,
} from "../blocks";

type Block = Record<string, unknown>;

interface BedrockUsage {
  inputTokens?: number;
  outputTokens?: number;
  totalTokens?: number;
}

// Image and video blocks carry their bytes inline (base64 once logged) and their format apart.
const mediaUrlOf = (kind: MediaKind, media: unknown): string | undefined => {
  if (!isPlainObject(media)) return undefined;
  const m = media as Record<string, unknown>;
  if (!isPlainObject(m.source)) return undefined;
  const bytes = (m.source as Record<string, unknown>).bytes;
  return inlineDataUrl(
    bytes,
    isString(m.format) ? `${kind}/${m.format}` : undefined,
  );
};

// A tool result's content is a list of text, json, image or document blocks.
const toolResultCode = (toolResult: Block): string => {
  const content = toolResult.content;
  if (!isArray(content)) return formatJson(content ?? "");
  return content
    .map((item) => {
      if (isPlainObject(item) && isString(item.text)) {
        return formatJson(item.text);
      }
      if (isPlainObject(item) && "json" in item) return formatJson(item.json);
      return formatJson(item);
    })
    .join("\n");
};

const reasoningTextOf = (reasoning: unknown): string | undefined => {
  if (!isPlainObject(reasoning)) return undefined;
  const text = (reasoning as Record<string, unknown>).reasoningText;
  return isPlainObject(text) && isString((text as Block).text)
    ? ((text as Block).text as string)
    : undefined;
};

const mapBlocks = (
  content: unknown,
  role: MessageRole,
): LLMBlockDescriptor[] => {
  if (!isArray(content)) return [];

  const blocks: LLMBlockDescriptor[] = [];
  content.forEach((value, index) => {
    // A cache checkpoint marks where the prompt cache ends; it has no content to show
    if (!isPlainObject(value) || "cachePoint" in value) return;
    const block = value as Block;
    const imageUrl = mediaUrlOf("image", block.image);
    const videoUrl = mediaUrlOf("video", block.video);
    const reasoning = reasoningTextOf(block.reasoningContent);

    if (isString(block.text)) {
      blocks.push(textBlock(block.text, role));
    } else if (imageUrl) {
      blocks.push(mediaBlock("image", imageUrl, `Image ${index + 1}`));
    } else if (videoUrl) {
      blocks.push(mediaBlock("video", videoUrl, `Video ${index + 1}`));
    } else if (reasoning) {
      blocks.push(textBlock(reasoning, role));
    } else if (isPlainObject(block.toolUse)) {
      const toolUse = block.toolUse as Block;
      blocks.push(
        codeBlock(
          formatJson(toolUse.input ?? {}),
          isString(toolUse.name) ? toolUse.name : "Tool call",
        ),
      );
    } else if (isPlainObject(block.toolResult)) {
      blocks.push(
        codeBlock(toolResultCode(block.toolResult as Block), "Tool result"),
      );
    } else {
      // Anything else is shown as JSON, without inline file bytes, so nothing the model sent is hidden
      const key = Object.keys(block)[0];
      blocks.push(
        codeBlock(formatJson(omit(block, [`${key}.source.bytes`])), key),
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
    (block) => isPlainObject(block) && isPlainObject(block.toolResult),
  )
    ? "tool"
    : (message.role as MessageRole);

const mapMessage = (
  message: Record<string, unknown>,
  id: string,
): LLMMessageDescriptor => {
  const role = roleOf(message);
  return { id, role, blocks: mapBlocks(message.content, role) };
};

const mapInput = (data: Record<string, unknown>): LLMMapperResult => {
  const messages: LLMMessageDescriptor[] = [];
  const systemBlocks = mapBlocks(data.system, "system");
  if (systemBlocks.length > 0) {
    messages.push({ id: "input-0", role: "system", blocks: systemBlocks });
  }

  (isArray(data.messages) ? data.messages : []).forEach((value) => {
    if (!isPlainObject(value)) return;
    messages.push(
      mapMessage(value as Record<string, unknown>, `input-${messages.length}`),
    );
  });
  return { messages };
};

const usageOf = (usage: unknown): LLMMapperResult["usage"] | undefined => {
  if (!isPlainObject(usage)) return undefined;
  const u = usage as BedrockUsage;
  if (!isNumber(u.inputTokens) && !isNumber(u.outputTokens)) return undefined;
  return {
    prompt_tokens: u.inputTokens,
    completion_tokens: u.outputTokens,
    total_tokens: u.totalTokens ?? (u.inputTokens ?? 0) + (u.outputTokens ?? 0),
  };
};

const mapOutput = (data: Record<string, unknown>): LLMMapperResult => {
  const output = data.output as Record<string, unknown>;
  const message = mapMessage(
    output.message as Record<string, unknown>,
    "output-0",
  );
  if (isString(data.stopReason)) {
    message.finishReason = data.stopReason;
  }
  return { messages: [message], usage: usageOf(data.usage) };
};

export const mapBedrockMessages: FormatMapper = (data, prettifyConfig) => {
  if (!isPlainObject(data)) return { messages: [] };
  const d = data as Record<string, unknown>;

  if (prettifyConfig?.fieldType === "input") return mapInput(d);
  if (
    prettifyConfig?.fieldType === "output" &&
    isPlainObject(d.output) &&
    isPlainObject((d.output as Record<string, unknown>).message)
  ) {
    return mapOutput(d);
  }
  return { messages: [] };
};
