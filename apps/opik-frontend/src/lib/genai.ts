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
}

export interface GenAITextPart extends GenAIPart {
  type: "text" | "reasoning";
  content: string;
}

/** A GenAI semantic-convention part: an object with a string `type`. */
export const isGenAIPart = (
  part: unknown,
): part is GenAIPart & { type: string } =>
  isObject(part) && isString((part as GenAIPart).type);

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
  return `[${isString(part.modality) && !isEmpty(part.modality) ? part.modality : part.type}]`;
};

/** The last non-empty text part of GenAI parts, else the last non-empty reasoning part. */
export const getGenAITextPreview = (parts: unknown[]): string | undefined =>
  findLastNonEmptyContent(parts, "text") ??
  findLastNonEmptyContent(parts, "reasoning");

/** A label for the last typed part that isn't text or reasoning (`Tool call: <name>`, `[<modality>]`, `[<type>]`). */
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
