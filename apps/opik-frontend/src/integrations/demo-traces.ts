import {
  FINAL_LOG_TEMPLATE,
  REAL_LOGS_PLACEHOLDER,
} from "@/integrations/integration-logs";

export type DemoRun = {
  name: string;
  model: string;
  provider: string;
  answer: string;
  promptTokens: number;
  completionTokens: number;
  durationMs: number;
};

export const DEMO_PROMPT = "In one sentence, why do AI agents need tracing?";

const DEMO_RUNS: Record<string, DemoRun> = {
  openai: {
    name: "chat_completion_create",
    model: "gpt-4o-mini",
    provider: "openai",
    answer:
      "Because when an agent goes wrong, a trace shows you exactly which step, tool call or prompt caused it.",
    promptTokens: 16,
    completionTokens: 23,
    durationMs: 1029,
  },
  "function-decorators": {
    name: "generate_response",
    model: "gpt-4o-mini",
    provider: "openai",
    answer:
      "AI agents need tracing because it records every LLM call and tool call with its input, output, latency and cost, so you can see the exact step that went wrong and fix it.",
    promptTokens: 74,
    completionTokens: 37,
    durationMs: 1481,
  },
  anthropic: {
    name: "anthropic_messages_create",
    model: "claude-sonnet-4-6",
    provider: "anthropic",
    answer:
      "Agents make dozens of hidden decisions per task, and tracing turns that black box into a step-by-step record you can debug, evaluate and improve.",
    promptTokens: 19,
    completionTokens: 31,
    durationMs: 1962,
  },
  deepseek: {
    name: "chat_completion_create",
    model: "deepseek-chat",
    provider: "deepseek",
    answer:
      "Tracing lets you see every reasoning step and tool call an agent makes, so you can find and fix failures fast. 🔍",
    promptTokens: 21,
    completionTokens: 25,
    durationMs: 1408,
  },
  gemini: {
    name: "generate_content",
    model: "gemini-2.0-flash-001",
    provider: "google_ai",
    answer:
      "Tracing gives you visibility into every LLM call, tool use and decision an agent makes, so you can debug failures and measure quality.",
    promptTokens: 12,
    completionTokens: 27,
    durationMs: 1166,
  },
  langchain: {
    name: "OpenAI",
    model: "gpt-3.5-turbo-instruct",
    provider: "openai",
    answer:
      "Tracing helps developers understand, debug and improve the decisions their AI agents make at each step.",
    promptTokens: 12,
    completionTokens: 19,
    durationMs: 1011,
  },
  openrouter: {
    name: "chat_completion_create",
    model: "openai/gpt-4",
    provider: "openrouter",
    answer:
      "Without tracing, you can see what an agent answered but not why it answered that way.",
    promptTokens: 16,
    completionTokens: 18,
    durationMs: 1617,
  },
  ollama: {
    name: "ollama_llm_call",
    model: "llama3.1",
    provider: "ollama",
    answer:
      "Tracing records every step an AI agent takes, which makes it possible to debug errors and improve its performance over time.",
    promptTokens: 21,
    completionTokens: 24,
    durationMs: 723,
  },
};

export const getDemoRun = (integrationId: string): DemoRun | undefined =>
  DEMO_RUNS[integrationId];

export const buildDemoConsoleLogs = (
  integrationId: string,
  demoRun: DemoRun,
  installCommand: string,
) => [
  "Initializing Opik demo console",
  `%cmd% ${installCommand}`,
  `%cmd% python ${integrationId.replaceAll("-", "_")}_example.py`,
  ...demoRun.answer.split("\n"),
  REAL_LOGS_PLACEHOLDER,
  FINAL_LOG_TEMPLATE,
  "%cmd% sh shutdown_console.sh",
];
