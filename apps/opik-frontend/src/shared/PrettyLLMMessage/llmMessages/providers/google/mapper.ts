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
  isRemoteUrl,
  mediaBlock,
  mediaKindOf,
  textBlock,
} from "../blocks";
import { isGeminiContent, isGeminiPart } from "./detector";

type Part = Record<string, unknown>;

// Reads a field the Python SDK logs in snake_case and the REST and JS SDKs in camelCase.
const field = (
  value: Record<string, unknown>,
  snakeCase: string,
  camelCase: string,
): unknown => value[snakeCase] ?? value[camelCase];

const mapPart = (
  part: Part,
  role: MessageRole,
  index: number,
): LLMBlockDescriptor => {
  if (isString(part.text)) return textBlock(part.text, role);

  const inlineData = field(part, "inline_data", "inlineData");
  if (isPlainObject(inlineData)) {
    const data = inlineData as Record<string, unknown>;
    const mimeType = field(data, "mime_type", "mimeType");
    const kind = mediaKindOf(mimeType);
    const url = inlineDataUrl(data.data, mimeType);
    if (kind && url) return mediaBlock(kind, url, `${kind} ${index + 1}`);
    return codeBlock(formatJson(omit(data, "data")), "Inline data");
  }

  const fileData = field(part, "file_data", "fileData");
  if (isPlainObject(fileData)) {
    const data = fileData as Record<string, unknown>;
    const kind = mediaKindOf(field(data, "mime_type", "mimeType"));
    const uri = field(data, "file_uri", "fileUri");
    // A gs:// or Files API URI can't be loaded by the browser, so it is shown as data
    if (kind && isRemoteUrl(uri)) {
      return mediaBlock(kind, uri, `${kind} ${index + 1}`);
    }
    return codeBlock(formatJson(data), "File");
  }

  const functionCall = field(part, "function_call", "functionCall");
  if (isPlainObject(functionCall)) {
    const call = functionCall as Record<string, unknown>;
    return codeBlock(
      formatJson(call.args ?? {}),
      isString(call.name) ? call.name : "Function call",
    );
  }

  const functionResponse = field(part, "function_response", "functionResponse");
  if (isPlainObject(functionResponse)) {
    const response = functionResponse as Record<string, unknown>;
    return codeBlock(
      formatJson(response.response ?? ""),
      isString(response.name) ? response.name : "Function response",
    );
  }

  const executableCode = field(part, "executable_code", "executableCode");
  if (isPlainObject(executableCode)) {
    const code = (executableCode as Record<string, unknown>).code;
    return codeBlock(
      isString(code) ? code : formatJson(executableCode),
      "Executable code",
    );
  }

  const executionResult = field(
    part,
    "code_execution_result",
    "codeExecutionResult",
  );
  if (isPlainObject(executionResult)) {
    const output = (executionResult as Record<string, unknown>).output;
    return codeBlock(
      isString(output) ? output : formatJson(executionResult),
      "Code execution result",
    );
  }

  return codeBlock(formatJson(part), "Part");
};

const isFunctionResponse = (part: unknown): boolean =>
  isPlainObject(part) &&
  isPlainObject(field(part as Part, "function_response", "functionResponse"));

// Gemini names the assistant "model"; a turn that only returns function results reads as a tool message.
const roleOf = (role: unknown, parts: unknown[]): MessageRole => {
  if (parts.length > 0 && parts.every(isFunctionResponse)) return "tool";
  if (role === "model") return "assistant";
  if (role === "function" || role === "tool") return "tool";
  return "user";
};

const mapParts = (parts: unknown[], role: MessageRole): LLMBlockDescriptor[] =>
  parts
    .filter((part): part is Part => isPlainObject(part))
    .map((part, index) => mapPart(part, role, index));

const mapContent = (
  content: Record<string, unknown>,
  id: string,
): LLMMessageDescriptor => {
  const parts = isArray(content.parts) ? content.parts : [];
  const role = roleOf(content.role, parts);
  return { id, role, blocks: mapParts(parts, role) };
};

// The system instruction is a string, a list of them, a Part or a Content.
const systemPartsOf = (instruction: unknown): unknown[] => {
  if (isString(instruction)) return [{ text: instruction }];
  if (isGeminiContent(instruction)) {
    return (instruction as Record<string, unknown>).parts as unknown[];
  }
  if (isGeminiPart(instruction)) return [instruction];
  if (isArray(instruction)) {
    return instruction.map((item) => (isString(item) ? { text: item } : item));
  }
  return [];
};

const mapInput = (data: Record<string, unknown>): LLMMapperResult => {
  const messages: LLMMessageDescriptor[] = [];
  const config = isPlainObject(data.config)
    ? (data.config as Record<string, unknown>)
    : {};
  const systemBlocks = mapParts(
    systemPartsOf(
      field(config, "system_instruction", "systemInstruction") ??
        field(data, "system_instruction", "systemInstruction"),
    ),
    "system",
  );
  if (systemBlocks.length > 0) {
    messages.push({ id: "input-0", role: "system", blocks: systemBlocks });
  }

  const contents = data.contents;
  const items = isArray(contents) ? contents : [contents];
  // Strings and Parts between Contents make up one user turn, as the SDK sends them
  let pendingParts: unknown[] = [];
  const flushPendingParts = () => {
    if (pendingParts.length === 0) return;
    messages.push(
      mapContent(
        { role: "user", parts: pendingParts },
        `input-${messages.length}`,
      ),
    );
    pendingParts = [];
  };

  items.forEach((item) => {
    if (isString(item)) {
      pendingParts.push({ text: item });
    } else if (isGeminiContent(item)) {
      flushPendingParts();
      messages.push(
        mapContent(item as Record<string, unknown>, `input-${messages.length}`),
      );
    } else if (isGeminiPart(item)) {
      pendingParts.push(item);
    }
  });
  flushPendingParts();

  return { messages };
};

const usageOf = (usage: unknown): LLMMapperResult["usage"] | undefined => {
  if (!isPlainObject(usage)) return undefined;
  const u = usage as Record<string, unknown>;
  const prompt = field(u, "prompt_token_count", "promptTokenCount");
  const completion = field(u, "candidates_token_count", "candidatesTokenCount");
  const total = field(u, "total_token_count", "totalTokenCount");
  if (!isNumber(prompt) && !isNumber(completion) && !isNumber(total)) {
    return undefined;
  }
  return {
    prompt_tokens: isNumber(prompt) ? prompt : undefined,
    completion_tokens: isNumber(completion) ? completion : undefined,
    total_tokens: isNumber(total) ? total : undefined,
  };
};

const mapOutput = (data: Record<string, unknown>): LLMMapperResult => {
  const candidates = isArray(data.candidates) ? data.candidates : [];
  const messages = candidates
    .filter((candidate): candidate is Record<string, unknown> =>
      isPlainObject(candidate),
    )
    .map((candidate, index) => {
      const message: LLMMessageDescriptor = isPlainObject(candidate.content)
        ? mapContent(
            candidate.content as Record<string, unknown>,
            `output-${index}`,
          )
        : { id: `output-${index}`, role: "assistant", blocks: [] };
      const finishReason = field(candidate, "finish_reason", "finishReason");
      if (isString(finishReason)) message.finishReason = finishReason;
      return message;
    });

  return {
    messages,
    usage: usageOf(field(data, "usage_metadata", "usageMetadata")),
  };
};

export const mapGoogleMessages: FormatMapper = (data, prettifyConfig) => {
  if (!isPlainObject(data)) return { messages: [] };
  const d = data as Record<string, unknown>;

  if (prettifyConfig?.fieldType === "input") return mapInput(d);
  if (prettifyConfig?.fieldType === "output") return mapOutput(d);
  return { messages: [] };
};
