import isArray from "lodash/isArray";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import { FormatDetector } from "../../types";
import { byFieldType } from "../blocks";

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

// The other keys of a generateContent request, in both spellings.
const GEMINI_REQUEST_KEYS = [
  "model",
  "config",
  "system_instruction",
  "systemInstruction",
  "generation_config",
  "generationConfig",
  "safety_settings",
  "safetySettings",
  "tools",
  "tool_config",
  "toolConfig",
  "cached_content",
  "cachedContent",
];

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

// Plain text `contents` is too common a parameter to claim on its own: only beside other request keys, and no others.
const isGeminiRequest = (data: Record<string, unknown>): boolean => {
  const otherKeys = Object.keys(data).filter((key) => key !== "contents");
  return (
    otherKeys.length > 0 &&
    otherKeys.every((key) => GEMINI_REQUEST_KEYS.includes(key))
  );
};

// `contents` is a string, a Content, or a list of Contents, Parts and strings.
export const hasGeminiInputFormat = (data: unknown): boolean => {
  if (!isPlainObject(data)) return false;
  const d = data as Record<string, unknown>;
  const contents = d.contents;
  if (isString(contents)) return contents.length > 0 && isGeminiRequest(d);
  if (isGeminiContent(contents)) return true;
  if (!isArray(contents) || contents.length === 0) return false;
  if (contents.every(isString)) return isGeminiRequest(d);
  return contents.every(
    (item) => isString(item) || isGeminiContent(item) || isGeminiPart(item),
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
      // A candidate blocked by safety filters has a finish reason and no content (null from the Python SDK)
      return (
        isGeminiContent(c.content) ||
        (c.content == null &&
          (isString(c.finish_reason) || isString(c.finishReason)))
      );
    })
  );
};

/**
 * Detects Gemini generateContent requests (`contents`) and responses (`candidates`), in snake_case or camelCase.
 */
export const detectGoogleFormat: FormatDetector = byFieldType(
  hasGeminiInputFormat,
  hasGeminiOutputFormat,
  false,
);
