import { PROVIDER_TYPE } from "@/types/providers";

export type ExampleRun = {
  integrationId: string;
  name: string;
  model: string;
  provider: PROVIDER_TYPE;
  answer: string;
  durationMs: number;
  buildOutput: (answer: string) => object;
};

export const EXAMPLE_PROMPT = "In one sentence, why do AI agents need tracing?";

const OPENAI_RECORDED_ANSWER =
  "AI agents need tracing to make their multi-step decisions and tool interactions observable, so teams can debug failures and improve reliability.";
const OPENAI_RECORDED_DURATION_MS = 1508;
const ANTHROPIC_RECORDED_ANSWER =
  "AI agents need tracing to observe, debug, and understand the sequence of decisions, tool calls, and data flows that occur during execution, since their multi-step reasoning can be opaque and difficult to diagnose without a structured record.";
const ANTHROPIC_RECORDED_DURATION_MS = 2477;

// Prompt, model and printed lines match the integration's Python snippet.
export const EXAMPLE_RUNS = {
  openai: {
    integrationId: "openai",
    name: "chat_completion_create",
    model: "gpt-6-luna",
    provider: PROVIDER_TYPE.OPEN_AI,
    answer: OPENAI_RECORDED_ANSWER,
    durationMs: OPENAI_RECORDED_DURATION_MS,
    buildOutput: (answer) => ({
      choices: [
        {
          index: 0,
          finish_reason: "stop",
          message: { role: "assistant", content: answer },
        },
      ],
    }),
  },
  anthropic: {
    integrationId: "anthropic",
    name: "anthropic_messages_create",
    model: "claude-sonnet-4-6",
    provider: PROVIDER_TYPE.ANTHROPIC,
    answer: ANTHROPIC_RECORDED_ANSWER,
    durationMs: ANTHROPIC_RECORDED_DURATION_MS,
    buildOutput: (answer) => ({
      role: "assistant",
      stop_reason: "end_turn",
      content: [{ type: "text", text: answer }],
    }),
  },
} satisfies Record<string, ExampleRun>;
