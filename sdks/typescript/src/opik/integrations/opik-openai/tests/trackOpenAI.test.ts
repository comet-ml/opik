import OpenAI from "openai";
import { Stream } from "openai/streaming";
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

describe("trackOpenAI request errors", () => {
  const failures = {
    "a rejected promise": (error: Error) => async () => {
      throw error;
    },
    "a synchronous throw": (error: Error) => () => {
      throw error;
    },
  };

  const callFailing = async (
    fail: (error: Error) => (...args: unknown[]) => unknown,
    error: Error,
    withParent: boolean
  ) => {
    const target = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = {
      flush: vi.fn(),
      trace: vi.fn().mockReturnValue(target),
    } as unknown as Opik;
    const tracked = trackOpenAI(
      { chat: { completions: { create: fail(error) } } },
      withParent ? { parent: parent as never, client } : { client }
    );

    await expect(
      Promise.resolve().then(() =>
        tracked.chat.completions.create({
          model: "gpt-5.5",
          messages: [{ role: "user", content: "hi" }],
        })
      )
    ).rejects.toBe(error);

    return { parent, client, target: withParent ? parent : target };
  };

  describe.each(Object.entries(failures))("with %s", (_name, fail) => {
    it("records the error on a user-provided parent without ending it", async () => {
      const error = new Error(`boom_${crypto.randomUUID()}`);

      const { parent, client } = await callFailing(fail, error, true);

      expect(client.trace).not.toHaveBeenCalled();
      expect(parent.span).toHaveBeenCalledTimes(1);
      expect(parent.span.mock.calls[0][0].errorInfo.message).toBe(
        error.message
      );
      expect(parent.end).not.toHaveBeenCalled();
    });

    it("ends the trace it created when there is no user-provided parent", async () => {
      const error = new Error(`boom_${crypto.randomUUID()}`);

      const { target } = await callFailing(fail, error, false);

      expect(target.span).toHaveBeenCalledTimes(1);
      expect(target.span.mock.calls[0][0].errorInfo.message).toBe(
        error.message
      );
      expect(target.end).toHaveBeenCalledTimes(1);
    });
  });
});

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

  it("records the stream error on a user-provided parent without ending it", async () => {
    const message = `reset_${crypto.randomUUID()}`;
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() };
    const tracked = trackOpenAI(
      {
        chat: {
          completions: {
            create: async function* () {
              yield chunk({ content: "partial" });
              throw new Error(message);
            },
          },
        },
      },
      { parent: parent as never, client: client as unknown as Opik }
    );

    const stream = await tracked.chat.completions.create({
      model: "gpt-5.5",
      messages: [{ role: "user", content: "hi" }],
      stream: true,
    });

    const consume = async () => {
      for await (const item of stream as AsyncIterable<unknown>) {
        expect(item).toBeDefined();
      }
    };

    await expect(consume()).rejects.toThrow(message);
    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].errorInfo).toMatchObject({ message });
    expect(parent.end).not.toHaveBeenCalled();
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

describe("trackOpenAI withResponse", () => {
  const messages: OpenAI.Chat.Completions.ChatCompletionMessageParam[] = [
    { role: "user", content: "hi" },
  ];
  const usage = { prompt_tokens: 3, completion_tokens: 5, total_tokens: 8 };

  const trackedClient = (body: string, contentType: string) => {
    const requestId = `req_${crypto.randomUUID()}`;
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() };
    const openai = new OpenAI({
      apiKey: "test",
      maxRetries: 0,
      fetch: async () =>
        new Response(body, {
          status: 200,
          headers: { "content-type": contentType, "x-request-id": requestId },
        }),
    });
    const tracked = trackOpenAI(openai, {
      parent: parent as never,
      client: client as unknown as Opik,
    });

    return { tracked, parent, client, requestId };
  };

  // the span goes to the given parent, not to a new trace
  const expectOneChildSpan = (
    parent: { span: ReturnType<typeof vi.fn> },
    client: { trace: ReturnType<typeof vi.fn> },
    output: Record<string, unknown>
  ) => {
    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
      provider: "openai",
      model: "gpt-5.5",
      input: { messages },
      output,
      usage,
    });
  };

  it("returns the data and the raw response of a completion", async () => {
    const answer = crypto.randomUUID();
    const completion: OpenAI.Chat.Completions.ChatCompletion = {
      id: "chatcmpl-1",
      object: "chat.completion",
      created: 0,
      model: "gpt-5.5",
      choices: [
        {
          index: 0,
          finish_reason: "stop",
          logprobs: null,
          message: { role: "assistant", content: answer, refusal: null },
        },
      ],
      usage,
    };
    const { tracked, parent, client, requestId } = trackedClient(
      JSON.stringify(completion),
      "application/json"
    );

    const { data, response, request_id } = await tracked.chat.completions
      .create({ model: "gpt-5.5", messages })
      .withResponse();

    expect(data.choices[0].message.content).toBe(answer);
    expect(response.headers.get("x-request-id")).toBe(requestId);
    expect(request_id).toBe(requestId);
    expectOneChildSpan(parent, client, { content: answer });
  });

  it("returns a traced stream with the raw response", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();
    // with include_usage, the last chunk has no choices and carries the usage
    const usageChunk = { ...chunk({}), choices: [], usage };
    const sse = [chunk({ content: first }), chunk({ content: second })]
      .concat(usageChunk)
      .map((item) => `data: ${JSON.stringify(item)}\n\n`)
      .concat("data: [DONE]\n\n")
      .join("");
    const { tracked, parent, client, requestId } = trackedClient(
      sse,
      "text/event-stream"
    );

    const { data, request_id } = await tracked.chat.completions
      .create({
        model: "gpt-5.5",
        messages,
        stream: true,
        stream_options: { include_usage: true },
      })
      .withResponse();
    for await (const item of data) {
      expect(item).toBeDefined();
    }

    expect(request_id).toBe(requestId);
    expectOneChildSpan(parent, client, { message: `${first}${second}` });
    expect(parent.span.mock.calls[0][0].output).toEqual({
      message: `${first}${second}`,
    });
  });
});

describe("trackOpenAI stream object", () => {
  const messages: OpenAI.Chat.Completions.ChatCompletionMessageParam[] = [
    { role: "user", content: "hi" },
  ];

  const streamingClient = (contents: string[]) => {
    const sse = contents
      .map((content) => `data: ${JSON.stringify(chunk({ content }))}\n\n`)
      .concat("data: [DONE]\n\n")
      .join("");
    const signals: AbortSignal[] = [];
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const openai = new OpenAI({
      apiKey: "test",
      maxRetries: 0,
      fetch: async (_url, init) => {
        if (init?.signal) signals.push(init.signal);
        return new Response(sse, {
          status: 200,
          headers: { "content-type": "text/event-stream" },
        });
      },
    });
    const tracked = trackOpenAI(openai, {
      parent: parent as never,
      client: { flush: vi.fn(), trace: vi.fn() } as unknown as Opik,
    });
    const createStream = () =>
      tracked.chat.completions.create({
        model: "gpt-5.5",
        messages,
        stream: true,
      });

    return { createStream, parent, signals };
  };

  const readContents = async (
    stream: AsyncIterable<OpenAI.Chat.Completions.ChatCompletionChunk>
  ) => {
    const contents: unknown[] = [];
    for await (const item of stream) {
      contents.push(item.choices[0].delta.content);
    }
    return contents;
  };

  it("keeps the controller that aborts the request", async () => {
    const { createStream, signals } = streamingClient(["hi"]);

    const stream = await createStream();
    expect(stream).toBeInstanceOf(Stream);
    stream.controller.abort();

    expect(signals).toHaveLength(1);
    expect(signals[0].aborted).toBe(true);
  });

  it("traces the chunks read through toReadableStream()", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();
    const { createStream, parent } = streamingClient([first, second]);

    const stream = await createStream();
    const text = await new Response(stream.toReadableStream()).text();
    const contents = text
      .trim()
      .split("\n")
      .map((line) => JSON.parse(line).choices[0].delta.content);

    expect(contents).toEqual([first, second]);
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].output).toEqual({
      message: `${first}${second}`,
    });
  });

  it("traces the chunks read through tee()", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();
    const { createStream, parent } = streamingClient([first, second]);

    const [left, right] = (await createStream()).tee();
    const [leftContents, rightContents] = await Promise.all([
      readContents(left),
      readContents(right),
    ]);

    expect(leftContents).toEqual([first, second]);
    expect(rightContents).toEqual([first, second]);
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].output).toEqual({
      message: `${first}${second}`,
    });
  });
});
