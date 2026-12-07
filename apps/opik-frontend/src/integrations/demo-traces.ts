// Recorded from one run of the OpenAI and Anthropic snippets with track_openai
// and track_anthropic. The Run button replays them, so no LLM call is made.

export type DemoTrace = {
  name: string;
  durationMs: number;
  input: object;
  output: object;
  metadata: object;
  tags: string[];
  model: string;
  provider: string;
  usage: Record<string, number>;
};

const HAIKU_PROMPT = {
  messages: [{ role: "user", content: "Write a haiku about AI engineering." }],
};

export const OPENAI_DEMO_TRACE: DemoTrace = {
  name: "chat_completion_create",
  durationMs: 820,
  input: HAIKU_PROMPT,
  output: {
    choices: [
      {
        finish_reason: "stop",
        index: 0,
        logprobs: null,
        message: {
          content:
            "Code and circuits hum\nAI engineers give life\nInnovation blooms",
          refusal: null,
          role: "assistant",
          annotations: [],
        },
      },
    ],
  },
  metadata: {
    model: "gpt-4o-mini-2024-07-18",
    created_from: "openai",
    type: "openai_chat",
    object: "chat.completion",
    service_tier: "default",
    usage: { completion_tokens: 16, prompt_tokens: 14, total_tokens: 30 },
  },
  tags: ["openai"],
  model: "gpt-4o-mini-2024-07-18",
  provider: "openai",
  usage: {
    completion_tokens: 16,
    prompt_tokens: 14,
    total_tokens: 30,
    "original_usage.completion_tokens": 16,
    "original_usage.prompt_tokens": 14,
    "original_usage.total_tokens": 30,
  },
};

export const ANTHROPIC_DEMO_TRACE: DemoTrace = {
  name: "anthropic_messages_create",
  durationMs: 1940,
  input: HAIKU_PROMPT,
  output: {
    content: [
      {
        citations: null,
        text: "Here's a haiku about AI engineering:\n\nCode flows like rivers\nNeural nets learn and grow deep\nMachines wake to think",
        type: "text",
      },
    ],
  },
  metadata: {
    base_url: "https://api.anthropic.com",
    model: "claude-sonnet-4-6",
    max_tokens: 1024,
    created_from: "anthropic",
    role: "assistant",
    stop_reason: "end_turn",
    type: "message",
    usage: { input_tokens: 15, output_tokens: 28 },
  },
  tags: ["anthropic"],
  model: "claude-sonnet-4-6",
  provider: "anthropic",
  usage: {
    completion_tokens: 28,
    prompt_tokens: 15,
    total_tokens: 43,
    "original_usage.input_tokens": 15,
    "original_usage.output_tokens": 28,
  },
};
