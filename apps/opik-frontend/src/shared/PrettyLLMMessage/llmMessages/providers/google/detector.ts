import isArray from "lodash/isArray";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import { FormatDetector } from "../../types";

// Part fields in both the Python SDK's snake_case and the REST and JS SDKs' camelCase.
const GEMINI_PART_KEYS = [
  "text",
  "inline_data",
  "inlineData",
  "file_data",
  "fileData",
  "function_call",
  "functionCall",
  "function_response",
  "functionResponse",
  "executable_code",
  "executableCode",
  "code_execution_result",
  "codeExecutionResult",
];

const GEMINI_ROLES = ["user", "model", "function", "tool"];

export const isGeminiPart = (part: unknown): boolean =>
  isPlainObject(part) &&
  !("type" in (part as object)) &&
  GEMINI_PART_KEYS.some((key) => key in (part as object));

export const isGeminiContent = (content: unknown): boolean => {
  if (!isPlainObject(content)) return false;
  const c = content as Record<string, unknown>;
  return (
    isArray(c.parts) &&
    c.parts.every(isGeminiPart) &&
    (c.role === undefined || GEMINI_ROLES.includes(c.role as string))
  );
};

// `contents` is a string, a Content, or a list of Contents, Parts and strings.
export const hasGeminiInputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const contents = (data as Record<string, unknown>).contents;
  if (isString(contents)) return contents.length > 0;
  if (isGeminiContent(contents)) return true;
  return (
    isArray(contents) &&
    contents.length > 0 &&
    contents.every(
      (item) => isString(item) || isGeminiContent(item) || isGeminiPart(item),
    )
  );
};

export const hasGeminiOutputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const candidates = (data as Record<string, unknown>).candidates;
  return (
    isArray(candidates) &&
    candidates.length > 0 &&
    candidates.every((candidate) => {
      if (!isPlainObject(candidate)) return false;
      const c = candidate as Record<string, unknown>;
      // A candidate blocked by safety filters has a finish reason and no content
      return (
        isGeminiContent(c.content) ||
        (c.content === undefined &&
          (isString(c.finish_reason) || isString(c.finishReason)))
      );
    })
  );
};

/**
 * Detects Gemini generateContent requests (`contents`) and responses (`candidates`), in snake_case or camelCase.
 */
export const detectGoogleFormat: FormatDetector = (data, prettifyConfig) => {
  if (prettifyConfig?.fieldType === "input") {
    return hasGeminiInputFormat(data);
  }
  if (prettifyConfig?.fieldType === "output") {
    return hasGeminiOutputFormat(data);
  }
  return false;
};
