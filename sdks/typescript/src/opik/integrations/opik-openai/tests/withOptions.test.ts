import OpenAI from "openai";
import type { Opik } from "opik";
import { trackOpenAI } from "../src";
import type { TrackOpikConfig } from "../src/types";

describe("trackOpenAI withOptions", () => {
  const messages: OpenAI.Chat.Completions.ChatCompletionMessageParam[] = [
    { role: "user", content: "hi" },
  ];

  const tracked = (config: TrackOpikConfig = {}) => {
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
    const requests: (RequestInit | undefined)[] = [];
    const openai = new OpenAI({
      apiKey: "test",
      maxRetries: 0,
      fetch: async (_url: unknown, init?: RequestInit) => {
        requests.push(init);
        return new Response(JSON.stringify(completion), {
          headers: { "content-type": "application/json" },
        });
      },
    });
    const trace = {
      span: vi.fn<(data: Record<string, unknown>) => void>(),
      update: vi.fn(),
      end: vi.fn(),
    };
    const client = {
      flush: vi.fn(),
      trace: vi.fn<(data: Record<string, unknown>) => typeof trace>(
        () => trace,
      ),
    };
    return {
      openai: trackOpenAI(openai, {
        ...config,
        client: client as unknown as Opik,
      }),
      trace,
      client,
      requests,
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

  it("logs calls made through the client it returns on the parent", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const { openai, client } = tracked({ parent: parent as never });

    await openai
      .withOptions({ timeout: 5_000 })
      .chat.completions.create({ model: "gpt-5.5", messages });

    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
      input: { messages },
    });
    expect(parent.update).not.toHaveBeenCalled();
  });

  it("tracks the client returned by chained withOptions() calls", async () => {
    const { openai, client, trace, requests } = tracked();
    const derived = openai
      .withOptions({ timeout: 5_000 })
      .withOptions({ defaultHeaders: { "x-test": "1" } });

    await derived.chat.completions.create({ model: "gpt-5.5", messages });
    await derived.flush();

    expect(derived.timeout).toBe(5_000);
    expect(new Headers(requests[0]?.headers).get("x-test")).toBe("1");
    expect(client.trace).toHaveBeenCalledTimes(1);
    expect(client.trace.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
    });
    expect(trace.span).toHaveBeenCalledTimes(1);
    expect(client.flush).toHaveBeenCalledTimes(1);
  });
});
