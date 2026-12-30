import castArray from "lodash/castArray";
import get from "lodash/get";
import isArray from "lodash/isArray";
import isObject from "lodash/isObject";
import isString from "lodash/isString";
import omit from "lodash/omit";
import truncate from "lodash/truncate";
import { Trace } from "@/types/traces";
import { prettifyMessage } from "@/lib/traces";
import { isValidJsonObject } from "@/lib/utils";

// A request can be thousands of characters long, more than its tooltip can show.
const MAX_TEXT_LENGTH = 500;

const JSON_OPENING_REGEX = /^\s*["[{]/;
// A bracket, or a whole string, so brackets inside strings do not count. The group is the string's closing quote.
const JSON_TOKEN_REGEX = /[[\]{}]|"(?:[^"\\]|\\[\s\S])*(")?/g;

// The API sends a long input as a string cut mid-JSON: it opens an object, a list or a text and never closes it. A
// request such as '{"order": 12} why does this fail?' closes it.
const isCutJson = (text: string) => {
  if (!JSON_OPENING_REGEX.test(text)) return false;
  let depth = 0;
  for (const [token, closingQuote] of text.matchAll(JSON_TOKEN_REGEX)) {
    if (token === "[" || token === "{") depth += 1;
    else if (token === "]" || token === "}") depth -= 1;
    else if (!closingQuote) return true;
    if (depth === 0) return false;
  }
  return true;
};

// LangChain also takes a message as a pair: ["human", "Where is my order?"].
const isMessagePair = (message: unknown): message is [string, unknown] =>
  isArray(message) && message.length === 2 && isString(message[0]);

const isChatMessage = (message: unknown) =>
  isMessagePair(message) ||
  (isObject(message) &&
    "content" in message &&
    ("role" in message || "type" in message));

const isChat = (value: unknown): value is unknown[] =>
  isArray(value) && value.some(isChatMessage);

// OpenAI Responses names a text part "input_text".
const normalizeContentPart = (part: unknown) =>
  isObject(part) && get(part, "type") === "input_text"
    ? { ...part, type: "text" }
    : part;

const normalizeChatMessage = (message: unknown) => {
  if (isMessagePair(message)) {
    const [role, content] = message;
    return { role: role === "human" ? "user" : role, content };
  }
  const content = get(message, "content");
  // MCP sampling sends one content part instead of a list of parts.
  return isObject(message) && isObject(content)
    ? { ...message, content: castArray(content).map(normalizeContentPart) }
    : message;
};

// prettifyMessage shows the last user message only for { messages: [{ role, content }] }. OpenAI Agents and Responses
// name the list "input", and there it joins all user messages.
const normalizeChatInput = (input: object) => {
  if (isChat(input)) return { messages: input.map(normalizeChatMessage) };
  for (const key of ["messages", "input"]) {
    const chat: unknown = get(input, key);
    if (isChat(chat)) {
      return { ...omit(input, key), messages: chat.map(normalizeChatMessage) };
    }
  }
  return input;
};

// A string is the request itself, or a whole input sent as JSON text. prettifyMessage would search the string for the
// first known field, which can be the system prompt.
const getMessage = (input: unknown): unknown => {
  const value =
    isString(input) && isValidJsonObject(input) ? JSON.parse(input) : input;
  return isObject(value)
    ? prettifyMessage(normalizeChatInput(value)).message
    : value;
};

// What the person wrote, or undefined when the input has no readable text.
export const getTraceRequestText = ({ input }: Trace): string | undefined => {
  // The first text in a cut input can be the system prompt or a document instead of the request.
  if (isString(input) && isCutJson(input)) return undefined;

  const message = getMessage(input);
  if (!isString(message) || isValidJsonObject(message)) return undefined;
  return truncate(message.trim(), { length: MAX_TEXT_LENGTH }) || undefined;
};
