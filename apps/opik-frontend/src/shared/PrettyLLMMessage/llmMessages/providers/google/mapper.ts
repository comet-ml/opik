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
  isRemoteUrl,
  Json,
  mediaBlock,
  mediaKindOf,
  onlyToolResults,
  textBlock,
  thinkingBlock,
  tokenUsage,
  toMessages,
  Turn,
  withFinishReason,
} from "../blocks";
import { isGeminiContent, isGeminiPart } from "./detector";

// Reads a field the Python SDK logs in snake_case and the REST and JS SDKs in camelCase.
const field = (value: Json, snakeCase: string, camelCase: string): unknown =>
  value[snakeCase] ?? value[camelCase];

const mapPart = (
  part: Json,
  role: MessageRole,
  index: number,
): LLMBlockDescriptor => {
  if (isString(part.text)) {
    return part.thought === true
      ? thinkingBlock(part.text)
      : textBlock(part.text, role);
  }

  const inlineData = field(part, "inline_data", "inlineData");
  if (isJson(inlineData)) {
    const mimeType = field(inlineData, "mime_type", "mimeType");
    const kind = mediaKindOf(mimeType);
    const url = inlineDataUrl(inlineData.data, mimeType);
    if (kind && url) return mediaBlock(kind, url, `${kind} ${index + 1}`);
    return codeBlock(formatJson(omit(inlineData, "data")), "Inline data");
  }

  const fileData = field(part, "file_data", "fileData");
  if (isJson(fileData)) {
    const kind = mediaKindOf(field(fileData, "mime_type", "mimeType"));
    const uri = field(fileData, "file_uri", "fileUri");
    // A gs:// or Files API URI can't be loaded by the browser, so it is shown as data
    if (kind && isRemoteUrl(uri)) {
      return mediaBlock(kind, uri, `${kind} ${index + 1}`);
    }
    return codeBlock(formatJson(fileData), "File");
  }

  const functionCall = field(part, "function_call", "functionCall");
  if (isJson(functionCall)) {
    return callBlock(functionCall.name, functionCall.args, "Function call");
  }

  const functionResponse = field(part, "function_response", "functionResponse");
  if (isJson(functionResponse)) {
    return codeBlock(
      formatJson(functionResponse.response ?? ""),
      isString(functionResponse.name)
        ? functionResponse.name
        : "Function response",
    );
  }

  const executableCode = field(part, "executable_code", "executableCode");
  if (isJson(executableCode)) {
    return codeBlock(
      isString(executableCode.code)
        ? executableCode.code
        : formatJson(executableCode),
      "Executable code",
    );
  }

  const executionResult = field(
    part,
    "code_execution_result",
    "codeExecutionResult",
  );
  if (isJson(executionResult)) {
    return codeBlock(
      isString(executionResult.output)
        ? executionResult.output
        : formatJson(executionResult),
      "Code execution result",
    );
  }

  return codeBlock(formatJson(part), "Part");
};

const mapParts = (parts: unknown[], role: MessageRole): LLMBlockDescriptor[] =>
  parts.filter(isJson).map((part, index) => mapPart(part, role, index));

// Gemini names the assistant "model"; a turn that only returns function results is a tool message.
const roleOf = (role: unknown, parts: unknown[]): MessageRole => {
  if (
    onlyToolResults(
      parts,
      (part) =>
        isJson(part) &&
        isJson(field(part, "function_response", "functionResponse")),
    )
  ) {
    return "tool";
  }
  if (role === "model") return "assistant";
  if (role === "function" || role === "tool") return "tool";
  return "user";
};

const toTurn = (content: Json): Turn => {
  const parts = isArray(content.parts) ? content.parts : [];
  const role = roleOf(content.role, parts);
  return { role, blocks: mapParts(parts, role) };
};

// The system instruction is a string, a list of them, a Part or a Content.
const systemPartsOf = (instruction: unknown): unknown[] => {
  if (isString(instruction)) return [{ text: instruction }];
  if (isGeminiContent(instruction))
    return (instruction as Json).parts as unknown[];
  if (isGeminiPart(instruction)) return [instruction];
  if (isArray(instruction)) {
    return instruction.map((item) => (isString(item) ? { text: item } : item));
  }
  return [];
};

// Strings and Parts between Contents make up one user turn, as the SDK sends them.
const contentTurns = (contents: unknown): Turn[] => {
  const turns: Turn[] = [];
  let pendingParts: unknown[] = [];
  const flushPendingParts = () => {
    if (pendingParts.length === 0) return;
    turns.push(toTurn({ role: "user", parts: pendingParts }));
    pendingParts = [];
  };

  (isArray(contents) ? contents : [contents]).forEach((item) => {
    if (isString(item)) {
      pendingParts.push({ text: item });
    } else if (isGeminiContent(item)) {
      flushPendingParts();
      turns.push(toTurn(item as Json));
    } else if (isGeminiPart(item)) {
      pendingParts.push(item);
    }
  });
  flushPendingParts();
  return turns;
};

const mapInput = (data: Json): LLMMapperResult => {
  const config = isJson(data.config) ? data.config : {};
  const instruction =
    field(config, "system_instruction", "systemInstruction") ??
    field(data, "system_instruction", "systemInstruction");
  return {
    messages: toMessages("input", [
      {
        role: "system",
        blocks: mapParts(systemPartsOf(instruction), "system"),
      },
      ...contentTurns(data.contents),
    ]),
  };
};

const mapOutput = (data: Json): LLMMapperResult => {
  const candidates = isArray(data.candidates) ? data.candidates : [];
  const usage = field(data, "usage_metadata", "usageMetadata");
  const counts = isJson(usage) ? usage : {};
  return {
    messages: toMessages(
      "output",
      candidates.filter(isJson).map((candidate) =>
        withFinishReason(
          // A candidate blocked by safety filters has no content
          isJson(candidate.content)
            ? toTurn(candidate.content)
            : { role: "assistant", blocks: [] },
          field(candidate, "finish_reason", "finishReason"),
        ),
      ),
    ),
    usage: tokenUsage({
      prompt: field(counts, "prompt_token_count", "promptTokenCount"),
      completion: field(
        counts,
        "candidates_token_count",
        "candidatesTokenCount",
      ),
      total: field(counts, "total_token_count", "totalTokenCount"),
    }),
  };
};

export const mapGoogleMessages: FormatMapper = byFieldType(
  mapInput,
  mapOutput,
  { messages: [] },
);
