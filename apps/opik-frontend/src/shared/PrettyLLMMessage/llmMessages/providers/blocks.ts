import isArray from "lodash/isArray";
import isString from "lodash/isString";
import PrettyLLMMessage from "@/shared/PrettyLLMMessage";
import {
  detectBase64MimeType,
  isBackendAttachmentPlaceholder,
} from "@/lib/images";
import { MessageRole } from "@/shared/PrettyLLMMessage/types";
import { LLMBlockDescriptor } from "../types";
import { isPlaceholder } from "../utils";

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
