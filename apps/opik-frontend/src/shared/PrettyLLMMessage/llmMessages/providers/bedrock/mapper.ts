import isArray from "lodash/isArray";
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
  Json,
  MediaKind,
  mediaBlock,
  onlyToolResults,
  textBlock,
  tokenUsage,
  toMessages,
  Turn,
  withFinishReason,
} from "../blocks";

// Image and video blocks carry their bytes inline (base64 once logged) and their format apart.
const mediaUrlOf = (kind: MediaKind, media: unknown): string | undefined => {
  if (!isJson(media) || !isJson(media.source)) return undefined;
  return inlineDataUrl(
    media.source.bytes,
    isString(media.format) ? `${kind}/${media.format}` : undefined,
  );
};

// A tool result's content is a list of text, json, image or document blocks.
const toolResultCode = (content: unknown): string => {
  if (!isArray(content)) return formatJson(content ?? "");
  return content
    .map((item) => {
      if (isJson(item) && isString(item.text)) return formatJson(item.text);
      if (isJson(item) && "json" in item) return formatJson(item.json);
      return formatJson(item);
    })
    .join("\n");
};

const reasoningTextOf = (reasoning: unknown): string | undefined =>
  isJson(reasoning) &&
  isJson(reasoning.reasoningText) &&
  isString(reasoning.reasoningText.text)
    ? reasoning.reasoningText.text
    : undefined;

const mapBlock = (
  block: Json,
  role: MessageRole,
  index: number,
): LLMBlockDescriptor => {
  if (isString(block.text)) return textBlock(block.text, role);
  const imageUrl = mediaUrlOf("image", block.image);
  if (imageUrl) return mediaBlock("image", imageUrl, `Image ${index + 1}`);
  const videoUrl = mediaUrlOf("video", block.video);
  if (videoUrl) return mediaBlock("video", videoUrl, `Video ${index + 1}`);
  const reasoning = reasoningTextOf(block.reasoningContent);
  if (reasoning) return textBlock(reasoning, role);
  if (isJson(block.toolUse)) {
    return callBlock(block.toolUse.name, block.toolUse.input, "Tool call");
  }
  if (isJson(block.toolResult)) {
    return codeBlock(toolResultCode(block.toolResult.content), "Tool result");
  }
  // Anything else is shown as JSON, without inline file bytes, so nothing the model sent is hidden
  const key = Object.keys(block)[0];
  return codeBlock(formatJson(omit(block, [`${key}.source.bytes`])), key);
};

const mapBlocks = (content: unknown, role: MessageRole): LLMBlockDescriptor[] =>
  isArray(content)
    ? content.flatMap((block, index) =>
        // A cache checkpoint marks where the prompt cache ends; it has no content to show
        isJson(block) && !("cachePoint" in block)
          ? [mapBlock(block, role, index)]
          : [],
      )
    : [];

const toTurn = (message: Json): Turn => {
  const role = onlyToolResults(
    message.content,
    (block) => isJson(block) && isJson(block.toolResult),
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

const mapOutput = (data: Json): LLMMapperResult => {
  if (!isJson(data.output) || !isJson(data.output.message)) {
    return { messages: [] };
  }
  const usage = isJson(data.usage) ? data.usage : {};
  return {
    messages: toMessages("output", [
      withFinishReason(toTurn(data.output.message), data.stopReason),
    ]),
    usage: tokenUsage(usage.inputTokens, usage.outputTokens, usage.totalTokens),
  };
};

export const mapBedrockMessages: FormatMapper = byFieldType(
  mapInput,
  mapOutput,
  { messages: [] },
);
