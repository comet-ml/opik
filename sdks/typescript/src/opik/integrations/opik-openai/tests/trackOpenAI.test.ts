import type OpenAI from "openai";
import type { Opik } from "opik";
import { trackOpenAI } from "../src";

type ToolCallDelta =
  OpenAI.Chat.Completions.ChatCompletionChunk.Choice.Delta.ToolCall;

const chunk = (delta: {
  content?: string;
  tool_calls?: ToolCallDelta[];
}): OpenAI.Chat.Completions.ChatCompletionChunk => ({
  id: "chatcmpl-1",
  object: "chat.completion.chunk",
  created: 0,
  model: "gpt-5.5",
  choices: [{ index: 0, delta, finish_reason: null, logprobs: null }],
});

const fakeOpenAI = (
  chunks: OpenAI.Chat.Completions.ChatCompletionChunk[],
  requests: unknown[]
) => ({
  chat: {
    completions: {
      create: async function* (params: unknown) {
        requests.push(params);
        yield* chunks;
      },
    },
  },
});

const drainStream = async (
  chunks: OpenAI.Chat.Completions.ChatCompletionChunk[]
) => {
  const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
  const client = { flush: vi.fn(), trace: vi.fn() } as unknown as Opik;
  const requests: unknown[] = [];
  const tracked = trackOpenAI(fakeOpenAI(chunks, requests), {
    parent: parent as never,
    client,
  });

  const stream = await tracked.chat.completions.create({
    model: "gpt-5.5",
    messages: [{ role: "user", content: "hi" }],
    stream: true,
  });
  // draining the stream is what records the span
  const received: OpenAI.Chat.Completions.ChatCompletionChunk[] = [];
  for await (const item of stream) {
    received.push(item);
  }

  return { parent, received, requests };
};

describe("trackOpenAI streaming", () => {
  it("records parallel tool calls and the leading text in the span output", async () => {
    const text = `text_${crypto.randomUUID()}`;
    const firstId = `call_${crypto.randomUUID()}`;
    const firstName = `fn_${crypto.randomUUID()}`;
    const firstArgs = JSON.stringify({ value: crypto.randomUUID() });
    const secondId = `call_${crypto.randomUUID()}`;
    const secondName = `fn_${crypto.randomUUID()}`;
    const secondArgs = JSON.stringify({ value: crypto.randomUUID() });
    const cut = Math.floor(firstArgs.length / 2);

    const { parent, received, requests } = await drainStream([
      chunk({ content: text }),
      chunk({
        tool_calls: [
          {
            index: 0,
            id: firstId,
            type: "function",
            function: { name: firstName, arguments: "" },
          },
        ],
      }),
      chunk({
        tool_calls: [
          { index: 0, function: { arguments: firstArgs.slice(0, cut) } },
        ],
      }),
      chunk({
        tool_calls: [
          {
            index: 1,
            id: secondId,
            type: "function",
            function: { name: secondName, arguments: secondArgs },
          },
        ],
      }),
      chunk({
        tool_calls: [
          { index: 0, function: { arguments: firstArgs.slice(cut) } },
        ],
      }),
    ]);

    const expectedOutput = {
      message: text,
      tool_calls: [
        {
          id: firstId,
          type: "function",
          function: { name: firstName, arguments: firstArgs },
        },
        {
          id: secondId,
          type: "function",
          function: { name: secondName, arguments: secondArgs },
        },
      ],
    };
    expect(requests).toHaveLength(1);
    expect(received).toHaveLength(5);
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].output).toEqual(expectedOutput);
    expect(parent.span.mock.calls[0][0].type).toBe("llm");
  });

  it("records only the message for a text stream", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();

    const { parent } = await drainStream([
      chunk({ content: first }),
      chunk({ content: second }),
    ]);

    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].output).toEqual({
      message: `${first}${second}`,
    });
  });
});

describe("trackOpenAI streaming that does not finish", () => {
  const trackedStream = async (
    create: (params: unknown) => AsyncGenerator<unknown>
  ) => {
    const trace = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn(() => trace) };
    const tracked = trackOpenAI(
      { chat: { completions: { create } } },
      { client: client as unknown as Opik }
    );

    const stream = await tracked.chat.completions.create({
      model: "gpt-5.5",
      messages: [{ role: "user", content: "hi" }],
      stream: true,
    });

    return { trace, stream: stream as AsyncIterable<unknown> };
  };

  it("records the error and ends the trace when the stream fails", async () => {
    const message = `reset_${crypto.randomUUID()}`;
    const { trace, stream } = await trackedStream(async function* () {
      yield chunk({ content: "partial" });
      throw new Error(message);
    });

    const consume = async () => {
      for await (const item of stream) {
        expect(item).toBeDefined();
      }
    };

    await expect(consume()).rejects.toThrow(message);
    expect(trace.span).toHaveBeenCalledTimes(1);
    expect(trace.span.mock.calls[0][0].errorInfo).toMatchObject({ message });
    expect(trace.end).toHaveBeenCalledTimes(1);
  });

  it("records the output read so far when the consumer stops early", async () => {
    const first = crypto.randomUUID();
    const { trace, stream } = await trackedStream(async function* () {
      yield chunk({ content: first });
      yield chunk({ content: crypto.randomUUID() });
    });

    for await (const item of stream) {
      expect(item).toBeDefined();
      break;
    }

    expect(trace.span).toHaveBeenCalledTimes(1);
    expect(trace.span.mock.calls[0][0].output).toEqual({ message: first });
    expect(trace.update).toHaveBeenCalledWith(
      expect.objectContaining({ output: { message: first } })
    );
  });
});

describe("trackOpenAI non-streaming", () => {
  it("records the completion as an llm span", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() } as unknown as Opik;
    const answer = crypto.randomUUID();
    const completion: OpenAI.Chat.Completions.ChatCompletion = {
      id: "chatcmpl-1",
      object: "chat.completion",
      created: 0,
      model: "gpt-5.5-2026-01-01",
      choices: [
        {
          index: 0,
          finish_reason: "stop",
          logprobs: null,
          message: { role: "assistant", content: answer, refusal: null },
        },
      ],
      usage: { prompt_tokens: 1, completion_tokens: 2, total_tokens: 3 },
    };
    const createCompletion = async (params: unknown) => {
      void params;
      return completion;
    };
    const tracked = trackOpenAI(
      {
        chat: { completions: { create: createCompletion } },
      },
      { parent: parent as never, client }
    );

    await tracked.chat.completions.create({
      model: "gpt-5.5",
      messages: [{ role: "user", content: "hi" }],
    });

    expect(parent.span).toHaveBeenCalledTimes(1);
    const span = parent.span.mock.calls[0][0];
    expect(span.type).toBe("llm");
    expect(span.model).toBe("gpt-5.5-2026-01-01");
    expect(span.input).toEqual({ messages: [{ role: "user", content: "hi" }] });
    expect(span.output).toEqual({
      role: "assistant",
      content: answer,
      refusal: null,
    });
    expect(span.usage).toEqual({
      prompt_tokens: 1,
      completion_tokens: 2,
      total_tokens: 3,
      "original_usage.prompt_tokens": 1,
      "original_usage.completion_tokens": 2,
      "original_usage.total_tokens": 3,
    });
  });
});

describe("trackOpenAI errors", () => {
  it("records a failed call as an llm span", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() } as unknown as Opik;
    const message = `boom_${crypto.randomUUID()}`;
    const failCompletion = async (params: unknown) => {
      void params;
      throw new Error(message);
    };
    const tracked = trackOpenAI(
      {
        chat: {
          completions: {
            create: failCompletion,
          },
        },
      },
      { parent: parent as never, client }
    );

    await expect(
      tracked.chat.completions.create({
        model: "gpt-5.5",
        messages: [{ role: "user", content: "hi" }],
      })
    ).rejects.toThrow(message);

    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].errorInfo.message).toBe(message);
    expect(parent.span.mock.calls[0][0].type).toBe("llm");
  });
});
