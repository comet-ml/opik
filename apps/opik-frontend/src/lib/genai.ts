import findLast from "lodash/findLast";
import isEmpty from "lodash/isEmpty";
import isObject from "lodash/isObject";
import isString from "lodash/isString";

/**
 * A message part of the OpenTelemetry GenAI semantic conventions
 * (gen_ai.input.messages / gen_ai.output.messages), which carry `parts` instead of `content`.
 */
export interface GenAIPart {
  type?: string;
  content?: unknown;
  text?: unknown;
  name?: string;
  arguments?: unknown;
  response?: unknown;
  modality?: string;
  mime_type?: string;
  uri?: string;
  type_original?: string;
  server_tool_call?: unknown;
  server_tool_call_response?: unknown;
}

export interface GenAITextPart extends GenAIPart {
  type: "text" | "reasoning" | "transcription" | "compaction";
  content: string;
}

/** A GenAI semantic-convention part: an object with a string `type`. */
export const isGenAIPart = (
  part: unknown,
): part is GenAIPart & { type: string } =>
  isObject(part) && isString((part as GenAIPart).type);

/** The part types whose `content` is text to show. */
export const GENAI_TEXT_PART_TYPES: string[] = [
  "text",
  "reasoning",
  "transcription",
  "compaction",
];

export const isGenAITextPart = (
  part: unknown,
  types: string[] = ["text"],
): part is GenAITextPart =>
  isGenAIPart(part) && types.includes(part.type) && isString(part.content);

const findLastNonEmptyContent = (
  parts: unknown[],
  type: GenAITextPart["type"],
): string | undefined => {
  const part = findLast(
    parts,
    (candidate) =>
      isGenAITextPart(candidate, [type]) && !isEmpty(candidate.content),
  );
  return isGenAITextPart(part, [type]) ? part.content : undefined;
};

const getGenAIPartLabel = (part: GenAIPart): string => {
  if (part.type === "tool_call") {
    return isString(part.name) && !isEmpty(part.name)
      ? `Tool call: ${part.name}`
      : "Tool call";
  }
  if (
    part.type === "server_tool_call" &&
    isString(part.name) &&
    !isEmpty(part.name)
  ) {
    return `Server tool call: ${part.name}`;
  }
  if (
    part.type === "_OTHER" &&
    isString(part.type_original) &&
    !isEmpty(part.type_original)
  ) {
    return `[${part.type_original}]`;
  }
  return `[${isString(part.modality) && !isEmpty(part.modality) ? part.modality : part.type}]`;
};

/** The last non-empty text part of GenAI parts, else the last non-empty reasoning part, else the last transcription, else the last compaction summary. */
export const getGenAITextPreview = (parts: unknown[]): string | undefined =>
  findLastNonEmptyContent(parts, "text") ??
  findLastNonEmptyContent(parts, "reasoning") ??
  findLastNonEmptyContent(parts, "transcription") ??
  findLastNonEmptyContent(parts, "compaction");

/** A label for the last typed part that isn't text or reasoning (`Tool call: <name>`, `[<modality>]`, `[<type>]`, the original type of an `_OTHER` part). */
export const getGenAILabelPreview = (parts: unknown[]): string | undefined => {
  const labelled = findLast(
    parts,
    (part): part is GenAIPart =>
      isGenAIPart(part) && !["text", "reasoning"].includes(part.type),
  );
  return labelled ? getGenAIPartLabel(labelled) : undefined;
};

/**
 * A one-line preview of a GenAI message's parts: its last text part, else its last reasoning part,
 * else a label for its last other part (`Tool call: <name>`, `[<modality>]` for media, `[<type>]`).
 * Returns undefined when no part carries a type, so other formats (e.g. Gemini's untyped parts)
 * keep their own handling.
 */
export const getGenAIPartsPreview = (parts: unknown[]): string | undefined =>
  getGenAITextPreview(parts) ?? getGenAILabelPreview(parts);
