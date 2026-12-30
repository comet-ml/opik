import get from "lodash/get";
import isArray from "lodash/isArray";
import isObject from "lodash/isObject";
import isPlainObject from "lodash/isPlainObject";
import isString from "lodash/isString";
import truncate from "lodash/truncate";
import { Trace } from "@/types/traces";
import { prettifyMessage } from "@/lib/traces";

// A request can be thousands of characters long, more than its tooltip can show.
const MAX_TEXT_LENGTH = 500;

// Matches cut JSON too, but not a message such as "[urgent] Where is my order?".
const JSON_START_REGEX = /^\s*(\{\s*["}]|\[\s*["[{\]])/;

// LangChain also takes a message as a pair: ["human", "Where is my order?"].
const isMessagePair = (message: unknown): message is [string, unknown] =>
  isArray(message) && message.length === 2 && isString(message[0]);

const isChatMessage = (message: unknown) =>
  isMessagePair(message) ||
  (isObject(message) &&
    "content" in message &&
    ("role" in message || "type" in message));

const normalizeChatMessage = (message: unknown) => {
  if (isMessagePair(message)) {
    const [role, content] = message;
    return { role: role === "human" ? "user" : role, content };
  }
  const content = get(message, "content");
  // One content part instead of a list of parts, as in MCP sampling.
  return isObject(message) && isPlainObject(content)
    ? { ...message, content: [content] }
    : message;
};

// prettifyMessage reads a chat only as { messages: [{ role, content }] }.
const normalizeChatInput = (input: Trace["input"]) => {
  if (isArray(input)) {
    return input.some(isChatMessage)
      ? { messages: input.map(normalizeChatMessage) }
      : input;
  }
  const messages: unknown = get(input, "messages");
  return isArray(messages)
    ? { ...input, messages: messages.map(normalizeChatMessage) }
    : input;
};

// What the person wrote, or undefined when the input has no readable text.
export const getTraceRequestText = ({ input }: Trace): string | undefined => {
  // The API sends a long input as a string cut mid-JSON. The text prettifyMessage finds in it can be the system prompt
  // or a document instead of the request.
  if (isString(input) && JSON_START_REGEX.test(input)) return undefined;

  const { message } = prettifyMessage(normalizeChatInput(input));
  if (!isString(message) || JSON_START_REGEX.test(message)) return undefined;
  return truncate(message.trim(), { length: MAX_TEXT_LENGTH }) || undefined;
};
