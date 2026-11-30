import {
  detectLLMMessages,
  mapAndCombineMessages,
} from "@/shared/PrettyLLMMessage/llmMessages";

export const outputRendersAsMessages = (output: unknown): boolean => {
  if (!output || typeof output !== "object") return false;

  // A detected shape can still map to no messages, e.g. `{ output: "" }`,
  // which would leave the panel with an empty messages view.
  return (
    detectLLMMessages(output, { fieldType: "output" }).supported &&
    mapAndCombineMessages(undefined, output).messages.length > 0
  );
};
