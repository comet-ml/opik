import isString from "lodash/isString";
import { Trace } from "@/types/traces";
import { prettifyMessage } from "@/lib/traces";

// Matches cut JSON too, but not a message such as "[urgent] Where is my order?".
const JSON_START_REGEX = /^\s*(\{\s*["}]|\[\s*["[{\]])/;

// What the person wrote, or undefined when the input has no readable text.
export const getTraceRequestText = ({ input }: Trace): string | undefined => {
  // The API sends a long input as a string cut mid-JSON. The text prettifyMessage finds in it can be the system prompt
  // or a document instead of the request.
  if (isString(input) && JSON_START_REGEX.test(input)) return undefined;

  const { message } = prettifyMessage(input);
  if (!isString(message) || JSON_START_REGEX.test(message)) return undefined;
  return message.trim() || undefined;
};
