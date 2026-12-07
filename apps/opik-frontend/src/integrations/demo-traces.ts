import {
  FINAL_LOG_TEMPLATE,
  REAL_LOGS_PLACEHOLDER,
} from "@/integrations/integration-logs";

export type DemoRun = {
  name: string;
  model: string;
  provider: string;
  prompt: string;
  answer: string;
  promptTokens: number;
  completionTokens: number;
  durationMs: number;
};

const HAIKU_PROMPT = "Write a haiku about AI engineering.";

const DEMO_RUNS: Record<string, DemoRun> = {
  openai: {
    name: "chat_completion_create",
    model: "gpt-4o-mini",
    provider: "openai",
    prompt: HAIKU_PROMPT,
    answer: "Code and circuits hum\nAI engineers give life\nInnovation blooms",
    promptTokens: 14,
    completionTokens: 13,
    durationMs: 1029,
  },
  "function-decorators": {
    name: "generate_response",
    model: "gpt-4o-mini",
    provider: "openai",
    prompt: "Hi how are you?",
    answer:
      "I'm doing well, thank you for asking! What specific information are you looking for today?",
    promptTokens: 67,
    completionTokens: 21,
    durationMs: 1481,
  },
  anthropic: {
    name: "anthropic_messages_create",
    model: "claude-sonnet-4-6",
    provider: "anthropic",
    prompt: HAIKU_PROMPT,
    answer:
      "Code flows like rivers\nNeural nets learn and grow deep\nMachines wake to think",
    promptTokens: 15,
    completionTokens: 28,
    durationMs: 1962,
  },
  deepseek: {
    name: "chat_completion_create",
    model: "deepseek-chat",
    provider: "deepseek",
    prompt: "Hello",
    answer: "Hello! How can I assist you today? 😊",
    promptTokens: 11,
    completionTokens: 11,
    durationMs: 1408,
  },
  gemini: {
    name: "generate_content",
    model: "gemini-2.0-flash-001",
    provider: "google_ai",
    prompt: HAIKU_PROMPT,
    answer:
      "Code learns to think,\nAlgorithms weave their dreams,\nFuture takes its shape.",
    promptTokens: 7,
    completionTokens: 19,
    durationMs: 1166,
  },
  langchain: {
    name: "OpenAI",
    model: "gpt-3.5-turbo-instruct",
    provider: "openai",
    prompt: "Write a haiku about AI engineering",
    answer:
      "Lines of code take flight\nMachines learn from human minds\nThe future is built",
    promptTokens: 7,
    completionTokens: 19,
    durationMs: 1011,
  },
  openrouter: {
    name: "chat_completion_create",
    model: "openai/gpt-4",
    provider: "openrouter",
    prompt: "Hello, world!",
    answer: "Hello! How can I assist you today?",
    promptTokens: 11,
    completionTokens: 9,
    durationMs: 1617,
  },
  ollama: {
    name: "ollama_llm_call",
    model: "llama3.1",
    provider: "ollama",
    prompt: "Say this is a test",
    answer: "This is a test.",
    promptTokens: 15,
    completionTokens: 6,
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
