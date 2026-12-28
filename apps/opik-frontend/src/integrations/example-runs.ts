import { PROVIDER_TYPE } from "@/types/providers";

export type ExampleRun = {
  integrationId: string;
  name: string;
  model: string;
  provider: PROVIDER_TYPE;
  answer: string;
  buildOutput: (answer: string) => object;
};

export const EXAMPLE_PROMPT = "In one sentence, why do AI agents need tracing?";

// Prompt, model and printed lines match the integration's Python snippet.
export const EXAMPLE_RUNS = {
  openai: {
    integrationId: "openai",
    name: "chat_completion_create",
    model: "gpt-6-luna",
    provider: PROVIDER_TYPE.OPEN_AI,
    answer:
      "Because when an agent goes wrong, a trace shows you exactly which step, tool call or prompt caused it.",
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
    answer:
      "Agents make dozens of hidden decisions per task, and tracing turns that black box into a step-by-step record you can debug, evaluate and improve.",
    buildOutput: (answer) => ({
      role: "assistant",
      stop_reason: "end_turn",
      content: [{ type: "text", text: answer }],
    }),
  },
} satisfies Record<string, ExampleRun>;
