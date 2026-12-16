import omit from "lodash/omit";
import isEmpty from "lodash/isEmpty";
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

// Envelope metadata every chat completion carries. Listing these would put the
// hint under every OpenAI response, so they are left to the raw view silently.
const OPENAI_ENVELOPE_KEYS = [
  "id",
  "object",
  "created",
  "model",
  "system_fingerprint",
  "service_tier",
];

const ANTHROPIC_ENVELOPE_KEYS = ["id", "type", "role", "model"];

const GEMINI_ENVELOPE_KEYS = [
  "model_version",
  "modelVersion",
  "response_id",
  "responseId",
  "create_time",
  "createTime",
];

// Only the keys each mapper actually renders are treated as shown, so anything
// else a task returns (e.g. a LangGraph state's final `output` beside its
// `messages`) is reported as hidden.
const getUnrenderedOutput = (
  output: Record<string, unknown>,
  format: string | undefined,
): Record<string, unknown> => {
  if (format === "playground") return omit(output, "output");

  if (format === "openai") {
    return Array.isArray(output.choices)
      ? omit(output, ["choices", "usage", ...OPENAI_ENVELOPE_KEYS])
      : omit(output, ["text", "usage", "finish_reason"]);
  }

  if (format === "anthropic") {
    return omit(output, [
      "content",
      "stop_reason",
      "stop_sequence",
      "usage",
      ...ANTHROPIC_ENVELOPE_KEYS,
    ]);
  }

  if (format === "google") {
    return omit(output, [
      "candidates",
      "usage_metadata",
      "usageMetadata",
      ...GEMINI_ENVELOPE_KEYS,
    ]);
  }

  if (format === "bedrock") {
    return omit(output, ["output", "stopReason", "usage", "metrics"]);
  }

  if (format === "langchain") {
    if (Array.isArray(output.messages)) return omit(output, "messages");

    const remaining = omit(output, ["generations", "llm_output"]);
    const llmOutput = omit(
      (output.llm_output as Record<string, unknown>) ?? {},
      "token_usage",
    );
    return isEmpty(llmOutput)
      ? remaining
      : { ...remaining, llm_output: llmOutput };
  }

  return output;
};

/**
 * Top-level output keys the messages view does not render, for a hint that
 * points to the raw view. Empty when the output does not render as messages.
 */
export const getHiddenOutputKeys = (output: unknown): string[] => {
  // A bare message array is rendered in full; it has no keys of its own, and
  // `omit` would turn it into an object keyed by index.
  if (!outputRendersAsMessages(output) || Array.isArray(output)) return [];

  const { format } = detectLLMMessages(output, { fieldType: "output" });
  return Object.keys(
    getUnrenderedOutput(output as Record<string, unknown>, format),
  );
};
