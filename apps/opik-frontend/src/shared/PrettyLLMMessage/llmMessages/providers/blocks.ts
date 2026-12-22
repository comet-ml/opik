import isArray from "lodash/isArray";
import isNumber from "lodash/isNumber";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import PrettyLLMMessage from "@/shared/PrettyLLMMessage";
import {
  detectBase64MimeType,
  isBackendAttachmentPlaceholder,
} from "@/lib/images";
import { MessageRole } from "@/shared/PrettyLLMMessage/types";
import {
  LLMBlockDescriptor,
  LLMMapperResult,
  LLMMessageDescriptor,
} from "../types";
import { isPlaceholder } from "../utils";

export type Json = Record<string, unknown>;

export const isJson = (value: unknown): value is Json => isPlainObject(value);

// Calls the input or the output reader for a JSON object, `none` for anything else.
export const byFieldType =
  <T>(input: (data: Json) => T, output: (data: Json) => T, none: T) =>
  (data: unknown, prettifyConfig?: { fieldType?: "input" | "output" }): T => {
    if (!isJson(data)) return none;
    if (prettifyConfig?.fieldType === "input") return input(data);
    if (prettifyConfig?.fieldType === "output") return output(data);
    return none;
  };

export type Turn = Omit<LLMMessageDescriptor, "id">;

// Numbers the turns as messages, leaving out a system turn with nothing in it.
export const toMessages = (
  prefix: string,
  turns: Turn[],
): LLMMessageDescriptor[] =>
  turns
    .filter((turn) => turn.role !== "system" || turn.blocks.length > 0)
    .map((turn, index) => ({ ...turn, id: `${prefix}-${index}` }));

export const withFinishReason = (turn: Turn, finishReason: unknown): Turn =>
  isString(finishReason) ? { ...turn, finishReason } : turn;

export const tokenUsage = ({
  prompt,
  completion,
  total,
}: {
  prompt: unknown;
  completion: unknown;
  total?: unknown;
}): LLMMapperResult["usage"] => {
  if (!isNumber(prompt) && !isNumber(completion) && !isNumber(total)) {
    return undefined;
  }
  const promptTokens = isNumber(prompt) ? prompt : undefined;
  const completionTokens = isNumber(completion) ? completion : undefined;
  return {
    prompt_tokens: promptTokens,
    completion_tokens: completionTokens,
    total_tokens: isNumber(total)
      ? total
      : (promptTokens ?? 0) + (completionTokens ?? 0),
  };
};

// How a format maps its content blocks and recognizes a tool result.
type MessageFormat = {
  mapBlocks: (content: unknown, role: MessageRole) => LLMBlockDescriptor[];
  isToolResult: (block: unknown) => boolean;
};

// A user turn that only returns tool results reads as a tool message.
export const messageTurn = (
  message: Json,
  { mapBlocks, isToolResult }: MessageFormat,
): Turn => {
  const role = onlyToolResults(message.content, isToolResult)
    ? "tool"
    : (message.role as MessageRole);
  return { role, blocks: mapBlocks(message.content, role) };
};

// A request with its system prompt beside the messages, as Anthropic and Bedrock Converse take it.
export const systemAndMessagesInput = (
  data: Json,
  format: MessageFormat,
): LLMMapperResult => ({
  messages: toMessages("input", [
    { role: "system", blocks: format.mapBlocks(data.system, "system") },
    ...(isArray(data.messages) ? data.messages.filter(isJson) : []).map(
      (message) => messageTurn(message, format),
    ),
  ]),
});

export const textBlock = (
  text: string,
  role: MessageRole,
): LLMBlockDescriptor => ({
  blockType: "text",
  component: PrettyLLMMessage.TextBlock,
  props: { children: text, role, showMoreButton: true },
});

export const codeBlock = (code: string, label: string): LLMBlockDescriptor => ({
  blockType: "code",
  component: PrettyLLMMessage.CodeBlock,
  props: { code, label },
});

// The model's reasoning, collapsed under the answer and left out of Open in Playground, which copies text blocks.
export const thinkingBlock = (text: string): LLMBlockDescriptor => ({
  blockType: "thinking",
  component: PrettyLLMMessage.ThinkingBlock,
  props: { text },
});

// Reasoning the provider encrypted: nobody can read it, so it stays as quiet as readable thinking.
export const redactedThinkingBlock = (): LLMBlockDescriptor => ({
  blockType: "thinking",
  component: PrettyLLMMessage.ThinkingBlock,
  props: {
    text: "The provider encrypted this reasoning, so it can't be shown.",
    label: "Thinking (redacted)",
    redacted: true,
  },
});

// A named call (tool use, function call) shown as its JSON arguments.
export const callBlock = (
  name: unknown,
  args: unknown,
  fallbackName: string,
): LLMBlockDescriptor =>
  codeBlock(formatJson(args ?? {}), isString(name) ? name : fallbackName);

export const formatJson = (value: unknown): string => {
  if (!isString(value)) return JSON.stringify(value, null, 2);
  try {
    return JSON.stringify(JSON.parse(value), null, 2);
  } catch {
    return value;
  }
};

export type MediaKind = "image" | "audio" | "video";

export const mediaKindOf = (mimeType: unknown): MediaKind | undefined => {
  if (!isString(mimeType)) return undefined;
  const kind = mimeType.split("/")[0];
  return kind === "image" || kind === "audio" || kind === "video"
    ? kind
    : undefined;
};

export const mediaBlock = (
  kind: MediaKind,
  url: string,
  name: string,
): LLMBlockDescriptor => {
  const media = [{ url, name: isPlaceholder(url) ? url : name }];
  if (kind === "image") {
    return {
      blockType: "image",
      component: PrettyLLMMessage.ImageBlock,
      props: { images: media },
    };
  }
  if (kind === "audio") {
    return {
      blockType: "audio",
      component: PrettyLLMMessage.AudioPlayerBlock,
      props: { audios: media },
    };
  }
  return {
    blockType: "video",
    component: PrettyLLMMessage.VideoBlock,
    props: { videos: media },
  };
};

export const isRemoteUrl = (value: unknown): value is string =>
  isString(value) && /^(data:|https?:\/\/)/i.test(value);

// A turn whose blocks are all tool results reads as a tool message.
export const onlyToolResults = (
  content: unknown,
  isToolResult: (block: unknown) => boolean,
): boolean =>
  isArray(content) && content.length > 0 && content.every(isToolResult);

/**
 * A URL the media blocks can load for inline base64 data. Attachment placeholders and data or remote URLs are
 * kept, so the blocks can resolve them as they do for the other formats.
 */
export const inlineDataUrl = (
  data: unknown,
  mimeType: unknown,
): string | undefined => {
  if (!isString(data) || data.length === 0) return undefined;
  if (
    isPlaceholder(data) ||
    isBackendAttachmentPlaceholder(data) ||
    isRemoteUrl(data)
  ) {
    return data;
  }
  const type =
    (isString(mimeType) && mimeType) ||
    detectBase64MimeType(data) ||
    "application/octet-stream";
  return `data:${type};base64,${data}`;
};
