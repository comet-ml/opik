import OpenAI from "openai";
import type { Opik } from "opik";
import { trackOpenAI } from "../src";

describe("trackOpenAI withOptions", () => {
  const messages: OpenAI.Chat.Completions.ChatCompletionMessageParam[] = [
    { role: "user", content: "hi" },
  ];

  const tracked = () => {
    const completion = {
      id: "chatcmpl-1",
      object: "chat.completion",
      created: 0,
      model: "gpt-5.5",
      choices: [
        {
          index: 0,
          finish_reason: "stop",
          message: { role: "assistant", content: "hello" },
        },
      ],
      usage: { prompt_tokens: 3, completion_tokens: 2, total_tokens: 5 },
    };
    const openai = new OpenAI({
      apiKey: "test",
      maxRetries: 0,
      fetch: async () =>
        new Response(JSON.stringify(completion), {
          headers: { "content-type": "application/json" },
        }),
    });
    const trace = {
      span: vi.fn<(data: Record<string, unknown>) => void>(),
      update: vi.fn(),
      end: vi.fn(),
    };
    const client = {
      flush: vi.fn(),
      trace: vi.fn<(data: Record<string, unknown>) => typeof trace>(
        () => trace
      ),
    };
    return {
      openai: trackOpenAI(openai, { client: client as unknown as Opik }),
      trace,
      client,
    };
  };

  it("traces calls made through the client it returns", async () => {
    const { openai, trace, client } = tracked();

    await openai
      .withOptions({ timeout: 5_000 })
      .chat.completions.create({ model: "gpt-5.5", messages });

    expect(client.trace).toHaveBeenCalledTimes(1);
    expect(client.trace.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
      input: { messages },
    });
    expect(trace.span).toHaveBeenCalledTimes(1);
    expect(trace.span.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
      type: "llm",
      model: "gpt-5.5",
      input: { messages },
      output: { role: "assistant", content: "hello" },
      usage: { prompt_tokens: 3, completion_tokens: 2, total_tokens: 5 },
    });
    expect(trace.update).toHaveBeenCalledTimes(1);
  });

  it("keeps the options of the client it returns", () => {
    const { openai } = tracked();

    expect(openai.withOptions({ timeout: 5_000 }).timeout).toBe(5_000);
  });
});
