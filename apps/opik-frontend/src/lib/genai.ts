import isObject from "lodash/isObject";
import isString from "lodash/isString";

/**
 * A message part of the OpenTelemetry GenAI semantic conventions
 * (gen_ai.input.messages / gen_ai.output.messages), which carry `parts` instead of `content`.
 */
export interface GenAIPart {
  type?: string;
  content?: unknown;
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

export const isGenAITextPart = (
  part: unknown,
  types: string[] = ["text"],
): part is GenAITextPart =>
  isObject(part) &&
  isString((part as GenAIPart).type) &&
  types.includes((part as GenAIPart).type as string) &&
  isString((part as GenAIPart).content);
