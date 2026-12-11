import get from "lodash/get";
import last from "lodash/last";
import findLast from "lodash/findLast";
import isArray from "lodash/isArray";
import isNumber from "lodash/isNumber";
import isObject from "lodash/isObject";
import isString from "lodash/isString";
import isEmpty from "lodash/isEmpty";
import isUndefined from "lodash/isUndefined";
import mergeWith from "lodash/mergeWith";
import { TAG_VARIANTS } from "@/ui/tag";
import { labelHash } from "@/lib/labelHash";
import { ExperimentItem } from "@/types/datasets";
import { Thread, TRACE_VISIBILITY_MODE } from "@/types/traces";
import { JsonObject } from "@/types/shared";
import { safelyParseJSON } from "@/lib/utils";
import { detectBase64MimeType, IMAGE_CHARS_REGEX } from "@/lib/images";
import {
  GENAI_TEXT_PART_TYPES,
  GenAIPart,
  getGenAILabelPreview,
  getGenAIPartsPreview,
  getGenAITextPreview,
  isGenAIPart,
} from "@/lib/genai";

const MESSAGES_DIVIDER = `\n\n  ----------------- \n\n`;

export const generateTagVariant = (label: string) =>
  TAG_VARIANTS[labelHash(label) % TAG_VARIANTS.length];

export const isObjectSpan = (object: object) =>
  Boolean(get(object, "trace_id", false));

export const isObjectThread = (object: object): object is Thread =>
  Boolean(get(object, "thread_model_id", false)) ||
  Boolean(get(object, "first_message", false)) ||
  Boolean(get(object, "last_message", false));

export const isNumericFeedbackScoreValid = (
  { min, max }: { min: number; max: number },
  value?: number | "",
) => isNumber(value) && value >= min && value <= max;

export const traceExist = (item: ExperimentItem) =>
  item.output || item.input || item.feedback_scores;

export const traceVisible = (item: ExperimentItem) =>
  item.trace_visibility_mode === TRACE_VISIBILITY_MODE.default;

type PrettifyMessageConfig = {
  type: "input" | "output";
};

type PrettifyMessageResponse = {
  message: object | string | undefined;
  prettified: boolean;
};

/**
 * Extracts the last human/user message content from an array of messages.
 * Supports both string content and array content (e.g., multimodal messages).
 * Used by LangGraph and LangChain prettify logic.
 */
const extractLastHumanMessageContent = (
  messages: unknown[],
): string | undefined => {
  const humanMessageContents: string[] = [];

  for (const m of messages) {
    if (isObject(m) && "type" in m && m.type === "human" && "content" in m) {
      // Content can be a string
      if (isString(m.content) && m.content !== "") {
        humanMessageContents.push(m.content);
      }
      // Or content can be an array with text content (e.g., multimodal messages)
      else if (isArray(m.content)) {
        const lastTextContent = findLast(
          m.content,
          (c) =>
            isObject(c) &&
            "type" in c &&
            c.type === "text" &&
            "text" in c &&
            isString(c.text) &&
            c.text !== "",
        );

        if (lastTextContent && "text" in lastTextContent) {
          humanMessageContents.push(lastTextContent.text);
        }
      }
    }
  }

  return humanMessageContents.length > 0
    ? last(humanMessageContents)
    : undefined;
};

// OpenTelemetry GenAI semantic-convention messages carry `parts` instead of `content`
const extractGenAIPartsPreview = (message: unknown): string | undefined => {
  if (!isObject(message) || !("parts" in message) || !isArray(message.parts)) {
    return undefined;
  }
  return getGenAIPartsPreview(message.parts);
};

const prettifyOpenAIMessageLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  if (
    config.type === "input" &&
    isObject(message) &&
    "messages" in message &&
    isArray(message.messages)
  ) {
    // Filter for user messages only, then get the last one
    const userMessages = message.messages.filter(
      (m) =>
        isObject(m) &&
        "role" in m &&
        m.role === "user" &&
        ("content" in m || "parts" in m),
    );
    const lastMessage = last(userMessages);
    const lastPartText = extractGenAIPartsPreview(lastMessage);
    if (lastPartText) {
      return lastPartText;
    }
    if (lastMessage && isObject(lastMessage) && "content" in lastMessage) {
      if (isString(lastMessage.content) && lastMessage.content.length > 0) {
        return lastMessage.content;
      } else if (isArray(lastMessage.content)) {
        const lastTextContent = findLast(
          lastMessage.content,
          (c) => c.type === "text",
        );

        if (
          lastTextContent &&
          "text" in lastTextContent &&
          isString(lastTextContent.text) &&
          lastTextContent.text.length > 0
        ) {
          return lastTextContent.text;
        }
      }
    }
  } else if (
    config.type === "output" &&
    isObject(message) &&
    "choices" in message &&
    isArray(message.choices)
  ) {
    const lastChoice = last(message.choices);
    if (
      lastChoice &&
      "message" in lastChoice &&
      isObject(lastChoice.message) &&
      "content" in lastChoice.message &&
      isString(lastChoice.message.content) &&
      lastChoice.message.content.length > 0
    ) {
      return lastChoice.message.content;
    }
  } else if (
    config.type === "output" &&
    isObject(message) &&
    "messages" in message &&
    isArray(message.messages)
  ) {
    // A conversation logged as output (e.g. by the Open WebUI Opik filter):
    // show the last assistant reply, mirroring the input branch above
    const lastAssistantMessage = findLast(
      message.messages,
      (m) => isObject(m) && "role" in m && m.role === "assistant",
    );
    const lastPartText = extractGenAIPartsPreview(lastAssistantMessage);
    if (lastPartText) {
      return lastPartText;
    }
    if (
      lastAssistantMessage &&
      isObject(lastAssistantMessage) &&
      "content" in lastAssistantMessage &&
      isString(lastAssistantMessage.content) &&
      lastAssistantMessage.content.length > 0
    ) {
      return lastAssistantMessage.content;
    }
  }
};

const prettifyOpenAIAgentsMessageLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  if (
    config.type === "input" &&
    isObject(message) &&
    "input" in message &&
    isArray(message.input)
  ) {
    const userMessages = message.input.filter(
      (m) =>
        isObject(m) &&
        "role" in m &&
        m.role === "user" &&
        "content" in m &&
        isString(m.content) &&
        m.content !== "",
    );

    if (userMessages.length > 0) {
      return userMessages.map((m) => m.content).join(MESSAGES_DIVIDER);
    }
  } else if (
    config.type === "output" &&
    isObject(message) &&
    "output" in message &&
    isArray(message.output)
  ) {
    const assistantMessageObjects = message.output.filter(
      (m) =>
        isObject(m) &&
        "role" in m &&
        m.role === "assistant" &&
        "type" in m &&
        m.type === "message" &&
        "content" in m &&
        isArray(m.content),
    );

    const userMessages = assistantMessageObjects.reduce<string[]>((acc, m) => {
      return acc.concat(
        m.content
          .filter(
            (c: unknown) =>
              isObject(c) &&
              "type" in c &&
              c.type === "output_text" &&
              "text" in c &&
              isString(c.text) &&
              c.text !== "",
          )
          .map((c: { text: string }) => c.text),
      );
    }, []);

    if (userMessages.length > 0) {
      return userMessages.join(MESSAGES_DIVIDER);
    }
  }

  return undefined;
};

const prettifyADKMessageLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  if (config.type === "input" && isObject(message)) {
    const unwrappedMessage =
      !("parts" in message) &&
      "contents" in message &&
      isArray(message.contents)
        ? last(message.contents)
        : message;

    if (
      isObject(unwrappedMessage) &&
      "parts" in unwrappedMessage &&
      isArray(unwrappedMessage.parts)
    ) {
      const lastPart = last(unwrappedMessage.parts);
      if (isObject(lastPart) && "text" in lastPart && isString(lastPart.text)) {
        return lastPart.text;
      }
    }
  } else if (
    config.type === "output" &&
    isObject(message) &&
    "content" in message &&
    isObject(message.content) &&
    "parts" in message.content &&
    isArray(message.content.parts)
  ) {
    const lastPart = last(message.content.parts);
    if (isObject(lastPart) && "text" in lastPart && isString(lastPart.text)) {
      return lastPart.text;
    }
  }
};

const prettifyLangGraphLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  if (
    config.type === "input" &&
    isObject(message) &&
    "messages" in message &&
    isArray(message.messages)
  ) {
    return extractLastHumanMessageContent(message.messages);
  } else if (
    config.type === "output" &&
    isObject(message) &&
    "messages" in message &&
    isArray(message.messages)
  ) {
    // Get the last AI message, and extract the string output from the various supported formats
    const aiMessages = [];

    // Iterate on all AI messages
    for (const m of message.messages) {
      if (isObject(m) && "type" in m && m.type === "ai" && "content" in m) {
        // The message can either contains a string attribute named `content`
        if (isString(m.content)) {
          aiMessages.push(m.content);
        }
        // Or content can be an array with text content. For example when using OpenAI chat model with the Responses API
        // https://python.langchain.com/docs/integrations/chat/openai/#responses-api
        else if (isArray(m.content)) {
          const textItems = m.content.filter(
            (c) =>
              isObject(c) &&
              "type" in c &&
              c.type === "text" &&
              "text" in c &&
              isString(c.text) &&
              c.text !== "",
          );

          // Check that there is only one text item
          if (textItems.length === 1) {
            aiMessages.push(textItems[0].text);
          }
        }
      }
    }

    if (aiMessages.length > 0) {
      return last(aiMessages);
    }
  }
};

const prettifyLangChainLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  // Some older models can return multiple generations, and Langchain can be
  // called with several prompts at the same time. When that happens, there is
  // no clear way to "know" which generation or prompt the user wants to see.
  // Given that it's not the common case, we should only prettify when there
  // is a single prompt and generation.
  if (
    config.type === "input" &&
    isObject(message) &&
    "messages" in message &&
    isArray(message.messages) &&
    message.messages.length == 1 &&
    isArray(message.messages[0])
  ) {
    return extractLastHumanMessageContent(message.messages[0]);
  } else if (
    config.type === "output" &&
    isObject(message) &&
    "generations" in message &&
    isArray(message.generations) &&
    message.generations.length == 1 &&
    isArray(message.generations[0])
  ) {
    // Get the last AI message
    const aiMessages = message.generations[0].filter(
      (m) =>
        isObject(m) &&
        "message" in m &&
        isObject(m.message) &&
        "kwargs" in m.message &&
        isObject(m.message.kwargs) &&
        "type" in m.message.kwargs &&
        m.message.kwargs.type === "ai" &&
        "text" in m &&
        isString(m.text) &&
        m.text !== "",
    );

    if (aiMessages.length > 0) {
      return last(aiMessages).text;
    }
  }
};

/**
 * Prettifies Demo project's blocks-based message format.
 *
 * Handles two formats:
 * - Direct: { blocks: [{ block_type: "text", text: "..." }] }
 * - Nested: { output: { blocks: [{ block_type: "text", text: "..." }] } }
 */
const prettifyDemoProjectLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  const extractTextFromBlocks = (blocks: unknown[]): string | undefined => {
    const textBlocks = blocks.filter(
      (block): block is { block_type: string; text: string } =>
        isObject(block) &&
        "block_type" in block &&
        block.block_type === "text" &&
        "text" in block &&
        isString(block.text) &&
        block.text.trim() !== "",
    );

    return textBlocks.length > 0
      ? textBlocks.map((block) => block.text).join("\n\n")
      : undefined;
  };

  // Handle direct blocks structure: { blocks: [...] }
  if (isObject(message) && "blocks" in message && isArray(message.blocks)) {
    return extractTextFromBlocks(message.blocks);
  }

  // Handle nested blocks structure: { output: { blocks: [...] } }
  if (
    config.type === "output" &&
    isObject(message) &&
    "output" in message &&
    isObject(message.output) &&
    "blocks" in message.output &&
    isArray(message.output.blocks)
  ) {
    return extractTextFromBlocks(message.output.blocks);
  }

  return undefined;
};

const UNTRUSTED_METADATA_BLOCK_RE =
  /^(?:[^\n]*\(untrusted metadata\):\s*```json\s*\n[\s\S]*?```\s*)+/;

// e.g. "[Fri 2026-03-06 11:35 GMT+1] "
const LEADING_TIMESTAMP_RE = /^\[[\w\s\-:+/]+\]\s*/;

const prettifyOpenClawMessageLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  if (!isObject(message)) return undefined;

  if (
    config.type === "input" &&
    "prompt" in message &&
    isString(message.prompt) &&
    "systemPrompt" in message &&
    isString(message.systemPrompt)
  ) {
    const stripped = message.prompt
      .replace(UNTRUSTED_METADATA_BLOCK_RE, "")
      .replace(LEADING_TIMESTAMP_RE, "")
      .trim();
    return stripped.length > 0 ? stripped : message.prompt;
  }

  if (
    config.type === "output" &&
    "output" in message &&
    isString(message.output) &&
    "lastAssistant" in message &&
    isObject(message.lastAssistant)
  ) {
    return message.output;
  }

  return undefined;
};

const OTEL_PROMPT_KEY = "gen_ai.prompt";
const OTEL_COMPLETION_KEY = "gen_ai.completion";

const prettifyCustomMessagingLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  if (!isObject(message)) return undefined;

  if (config.type === "input") {
    for (const prompt of [
      get(message, "prompt"),
      get(message, [OTEL_PROMPT_KEY]),
    ]) {
      if (!isArray(prompt)) continue;
      const userMessages = prompt.filter(
        (m) =>
          isObject(m) &&
          "role" in m &&
          m.role === "user" &&
          "content" in m &&
          isString(m.content) &&
          m.content !== "",
      );

      if (userMessages.length > 0) {
        return last(userMessages).content;
      }
    }
  } else if (config.type === "output") {
    if ("candidates" in message && isArray(message.candidates)) {
      const lastCandidate = last(message.candidates);
      if (
        lastCandidate &&
        isObject(lastCandidate) &&
        "content" in lastCandidate &&
        isObject(lastCandidate.content) &&
        "parts" in lastCandidate.content &&
        isArray(lastCandidate.content.parts)
      ) {
        const lastTextPart = findLast(
          lastCandidate.content.parts,
          (part) =>
            isObject(part) &&
            "text" in part &&
            isString(part.text) &&
            part.text !== "",
        );

        if (lastTextPart && "text" in lastTextPart) {
          return lastTextPart.text;
        }
      }
    }

    const completion = get(message, [OTEL_COMPLETION_KEY]);
    if (isArray(completion)) {
      const lastAssistantMessage = findLast(
        completion,
        (m) =>
          isObject(m) &&
          "role" in m &&
          m.role === "assistant" &&
          "content" in m &&
          isString(m.content) &&
          m.content !== "",
      );

      if (lastAssistantMessage && "content" in lastAssistantMessage) {
        return lastAssistantMessage.content;
      }
    }

    if ("output" in message && isArray(message.output)) {
      const lastAiMessage = findLast(
        message.output,
        (m) =>
          isObject(m) &&
          "type" in m &&
          m.type === "ai" &&
          "content" in m &&
          isString(m.content) &&
          m.content !== "",
      );

      if (lastAiMessage && "content" in lastAiMessage) {
        return lastAiMessage.content;
      }
    }
  }

  return undefined;
};

const prettifyGenericLogic = (
  message: object | string | undefined,
  config: PrettifyMessageConfig,
): string | undefined => {
  const PREDEFINED_KEYS_MAP = {
    input: [
      "question",
      "message",
      "messages",
      "user_input",
      "user_text",
      "query",
      "input_prompt",
      "prompt",
      "sys.query", // Dify
      "contents",
      "user_payload",
      "user_query",
      "input",
      "text",
      // some customer specific formats
      "query.body.question",
      "content",
    ],
    output: [
      "answer",
      "output",
      "response",
      "reply",
      "final_output",
      // some customer specific formats
      "answer.answer",
    ],
  };

  let unwrappedMessage = message;

  if (isObject(message) && Object.keys(message).length === 1) {
    unwrappedMessage = get(message, Object.keys(message)[0]);
  }

  if (isString(unwrappedMessage)) {
    return unwrappedMessage;
  }

  if (isObject(unwrappedMessage)) {
    if (Object.keys(unwrappedMessage).length === 1) {
      const value = get(unwrappedMessage, Object.keys(unwrappedMessage)[0]);

      if (isString(value)) {
        return value;
      }
    } else {
      for (const key of PREDEFINED_KEYS_MAP[config.type]) {
        const value = get(unwrappedMessage, key);
        if (isString(value)) {
          return value;
        }
      }
    }
  }
};

// Workaround: when the backend truncates large input/output JSON (truncate=true),
// it cuts the serialized string at ~10k chars, producing invalid JSON that can't
// be parsed. This extracts known text field values directly from the broken string.
// Can be removed if we instead truncate individual field values in the backend.
const KNOWN_TEXT_FIELDS: Record<string, string[]> = {
  input: ["question", "message", "query", "prompt", "input", "text", "content"],
  output: ["answer", "output", "response", "reply"],
};

const extractTextFieldFromTruncatedJson = (
  jsonString: string,
  config: PrettifyMessageConfig,
): string | undefined => {
  const fields = KNOWN_TEXT_FIELDS[config.type];
  if (!fields) return undefined;

  for (const field of fields) {
    const needle = `"${field}":"`;
    const idx = jsonString.indexOf(needle);
    if (idx === -1) continue;

    const valueStart = idx + needle.length;
    let i = valueStart;
    while (i < jsonString.length) {
      if (jsonString[i] === "\\") {
        i += 2;
      } else if (jsonString[i] === '"') {
        break;
      } else {
        i++;
      }
    }

    if (i <= valueStart || i >= jsonString.length) continue;

    try {
      return JSON.parse(`"${jsonString.slice(valueStart, i)}"`);
    } catch {
      continue;
    }
  }
  return undefined;
};

const JSON_STRING_VALUE = String.raw`"((?:[^"\\]|\\.)*)"`;
const BASE64_CHARS_REGEX = new RegExp(`^${IMAGE_CHARS_REGEX}$`);

const PARTIAL_PART_FIELDS = ["type", "content", "name", "modality"] as const;

/**
 * Reads the string fields of a part that truncation cut off. Only values whose string is complete
 * count, so a cut-off blob keeps its type and modality but not its content.
 */
const parsePartialGenAIPart = (partString: string): GenAIPart => {
  const part: Record<string, string> = {};
  PARTIAL_PART_FIELDS.forEach((field) => {
    const match = partString.match(
      new RegExp(`"${field}":` + JSON_STRING_VALUE),
    );
    if (!match) return;
    try {
      part[field] = JSON.parse(`"${match[1]}"`);
    } catch {
      // an invalid escape sequence leaves the field out
    }
  });
  return part;
};

/**
 * The visible start of a text-bearing part (text, reasoning, transcription, compaction) whose `content` string truncation cut off, followed
 * by an ellipsis, or the whole content when the cut came after its closing quote. An escape sequence
 * cut at the end is dropped so the rest still unescapes. With `assumeText`, a part whose `type` was
 * cut off (it comes after `content`) counts as text unless it carries a media modality or its content
 * is recognised base64 media.
 */
const getCutTextPartPreview = (
  partString: string,
  { assumeText = false }: { assumeText?: boolean } = {},
): string | undefined => {
  const part = parsePartialGenAIPart(partString);
  const isText = isGenAIPart(part)
    ? GENAI_TEXT_PART_TYPES.includes(part.type)
    : assumeText && isUndefined(part.modality);
  if (!isText) {
    return undefined;
  }
  const needle = '"content":"';
  const contentIndex = partString.indexOf(needle);
  if (contentIndex === -1) return undefined;

  const value = partString.slice(contentIndex + needle.length);
  let end = 0;
  // An unescaped quote closes the string: the content is complete, only the part was cut after it
  let complete = false;
  while (end < value.length) {
    if (value[end] === '"') {
      complete = true;
      break;
    }
    const length = value[end] !== "\\" ? 1 : value[end + 1] === "u" ? 6 : 2;
    if (end + length > value.length) break;
    end += length;
  }
  try {
    const visible = (JSON.parse(`"${value.slice(0, end)}"`) as string).replace(
      /[\uD800-\uDBFF]$/,
      "",
    );
    if (isEmpty(visible)) return undefined;
    // a cut-off blob whose type and modality came after its content: base64 only, with a media signature
    if (
      !isGenAIPart(part) &&
      BASE64_CHARS_REGEX.test(visible) &&
      detectBase64MimeType(visible)
    ) {
      return undefined;
    }
    return complete ? visible : `${visible}…`;
  } catch {
    return undefined;
  }
};

/**
 * Reads the parts of a message in a possibly truncated JSON string: every complete part, plus the
 * string fields of the part that truncation cut off, whose raw string is returned as `cutPart`.
 */
const extractPartsFromTruncatedJson = (
  message: string,
): { parts: unknown[]; cutPart?: string } => {
  const partsIndex = message.indexOf('"parts":[');
  if (partsIndex === -1) return { parts: [] };

  const parts: unknown[] = [];
  let partStart = -1;
  let depth = 0;
  let inString = false;
  for (let i = partsIndex + '"parts":['.length; i < message.length; i++) {
    const char = message[i];
    if (inString) {
      if (char === "\\") i++;
      else if (char === '"') inString = false;
    } else if (char === '"') inString = true;
    else if (char === "{" || char === "[") {
      if (depth === 0) partStart = i;
      depth++;
    } else if (char === "}" || char === "]") {
      if (depth === 0) return { parts };
      depth--;
      if (depth === 0) {
        parts.push(safelyParseJSON(message.slice(partStart, i + 1), true));
        partStart = -1;
      }
    }
  }
  if (partStart === -1) return { parts };
  const cutPart = message.slice(partStart);
  parts.push(parsePartialGenAIPart(cutPart));
  return { parts, cutPart };
};

/**
 * Returns the bounds of the JSON object that encloses the given index of a possibly truncated JSON
 * string: from its opening brace to its closing brace, or to the end of the string when truncation
 * cut it off (`closed` false).
 */
const findEnclosingJsonObject = (
  jsonString: string,
  index: number,
): { start: number; end: number; closed: boolean } => {
  const openBraces: number[] = [];
  let start = 0;
  let depth = 0;
  let inString = false;
  for (let i = 0; i < jsonString.length; i++) {
    if (i === index) {
      start = last(openBraces) ?? 0;
      depth = openBraces.length;
    }
    const char = jsonString[i];
    if (inString) {
      if (char === "\\") i++;
      else if (char === '"') inString = false;
    } else if (char === '"') inString = true;
    else if (char === "{") openBraces.push(i);
    else if (char === "}") {
      openBraces.pop();
      if (i > index && openBraces.length < depth) {
        return { start, end: i + 1, closed: true };
      }
    }
  }
  return { start, end: jsonString.length, closed: false };
};

/** Whether a JSON object string has the given key at its own level, not in a nested value. */
const hasTopLevelKey = (objectString: string, key: string): boolean => {
  const needle = `"${key}":`;
  let depth = 0;
  for (let i = 0; i < objectString.length; i++) {
    const char = objectString[i];
    if (char === '"') {
      if (depth === 1 && objectString.startsWith(needle, i)) return true;
      // skip the whole string, so braces and quotes inside it don't count
      for (i++; i < objectString.length && objectString[i] !== '"'; i++) {
        if (objectString[i] === "\\") i++;
      }
    } else if (char === "{" || char === "[") depth++;
    else if (char === "}" || char === "]") depth--;
  }
  return false;
};

/**
 * The parts preview of one message object of a truncated GenAI payload: its last complete text or
 * reasoning part, else the visible start of its cut text part, else a label for its last other part. A cut part whose `type` was cut off counts as
 * text when the message's other parts are typed, or when it is the only part and the payload carries
 * typed parts elsewhere. Returns null when the message has typed parts but nothing to preview, and
 * undefined when it holds no GenAI parts (e.g. Gemini's untyped `{ text }` parts).
 */
const getTruncatedGenAIMessagePreview = (
  messageString: string,
  jsonString: string,
): string | null | undefined => {
  const { parts, cutPart } = extractPartsFromTruncatedJson(messageString);
  const typed = parts.some(isGenAIPart);
  const assumeText =
    typed || (parts.length === 1 && jsonString.includes('"type":'));
  const cutText = cutPart && getCutTextPartPreview(cutPart, { assumeText });
  if (!typed && !cutText) return undefined;
  return (
    getGenAITextPreview(parts) || cutText || getGenAILabelPreview(parts) || null
  );
};

/**
 * GenAI semantic-convention messages in a truncated JSON string: returns the parts preview
 * (getGenAIPartsPreview) of the last user message (input) or assistant message (output). A large
 * inline blob part gets the payload truncated, so the string can't be parsed and the generic field
 * scan would pick the first text it finds, usually the system prompt. The message is the whole object
 * that holds the role key, so `parts` may come before or after `role`. When no message holds that
 * role key, the message that truncation cut into counts as the latest turn of the requested side if
 * its own role key was cut off (`parts` came first). Returns null when that message has typed parts
 * but nothing to preview, so the caller skips the generic scan, and undefined when the string holds
 * no such message, so other formats keep the generic scan.
 */
const extractGenAIPartsPreviewFromTruncatedJson = (
  jsonString: string,
  config: PrettifyMessageConfig,
): string | null | undefined => {
  if (!jsonString.includes('"parts":')) return undefined;

  const role = config.type === "input" ? "user" : "assistant";
  const roleIndex = jsonString.lastIndexOf(`"role":"${role}"`);
  if (roleIndex !== -1) {
    const { start, end } = findEnclosingJsonObject(jsonString, roleIndex);
    return getTruncatedGenAIMessagePreview(
      jsonString.slice(start, end),
      jsonString,
    );
  }

  const partsIndex = jsonString.lastIndexOf('"parts":[');
  if (partsIndex === -1) return undefined;
  const { start, closed } = findEnclosingJsonObject(jsonString, partsIndex);
  const cutMessage = jsonString.slice(start);
  if (closed || hasTopLevelKey(cutMessage, "role")) return undefined;
  return getTruncatedGenAIMessagePreview(cutMessage, jsonString);
};

export const prettifyMessage = (
  message: object | string | undefined,
  config: PrettifyMessageConfig = {
    type: "input",
  },
): PrettifyMessageResponse => {
  if (isString(message)) {
    const genAIText = extractGenAIPartsPreviewFromTruncatedJson(
      message,
      config,
    );
    const extracted = isUndefined(genAIText)
      ? extractTextFieldFromTruncatedJson(message, config)
      : genAIText;
    return {
      message: extracted || message,
      prettified: true,
    } as PrettifyMessageResponse;
  }
  try {
    let processedMessage = prettifyOpenAIMessageLogic(message, config);

    if (!isString(processedMessage)) {
      processedMessage = prettifyOpenAIAgentsMessageLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyADKMessageLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyLangGraphLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyLangChainLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyDemoProjectLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyOpenClawMessageLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyCustomMessagingLogic(message, config);
    }

    if (!isString(processedMessage)) {
      processedMessage = prettifyGenericLogic(message, config);
    }

    // attempt to improve JSON string if the message is serialised JSON string
    if (isString(processedMessage)) {
      const json = safelyParseJSON(processedMessage, true);

      if (!isEmpty(json)) {
        processedMessage = JSON.stringify(json, null, 2);
      }
    }

    return {
      message: processedMessage ? processedMessage : message,
      prettified: Boolean(processedMessage),
    } as PrettifyMessageResponse;
  } catch (error) {
    return {
      message,
      prettified: false,
    } as PrettifyMessageResponse;
  }
};

export const mergeSampleEntities = (entities: object[]): JsonObject =>
  entities.reduce<JsonObject>(
    (acc, entity) =>
      mergeWith(acc, entity, (objValue, srcValue) => {
        if (isObject(objValue) || isObject(srcValue)) return undefined;
        return objValue === undefined ? srcValue : objValue;
      }),
    {},
  );
