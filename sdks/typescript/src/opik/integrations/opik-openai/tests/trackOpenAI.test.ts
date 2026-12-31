import OpenAI from "openai";
import { ChatCompletionStream } from "openai/lib/ChatCompletionStream";
import { ResponseStream } from "openai/lib/responses/ResponseStream";
import type { RunnableToolFunctionWithParse } from "openai/lib/RunnableFunction";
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
    // the parent belongs to the caller, who ends it
    expect(parent.end).not.toHaveBeenCalled();
    expect(parent.update).not.toHaveBeenCalled();
  });

  it("leaves a parent passed in open when its stream fails", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() } as unknown as Opik;
    const message = `reset_${crypto.randomUUID()}`;
    const tracked = trackOpenAI(
      {
        chat: {
          completions: {
            create: async function* (params: unknown) {
              void params;
              yield chunk({ content: "partial" });
              throw new Error(message);
            },
          },
        },
      },
      { parent: parent as never, client }
    );

    const stream = (await tracked.chat.completions.create({
      model: "gpt-5.5",
      messages: [{ role: "user", content: "hi" }],
      stream: true,
    })) as AsyncIterable<unknown>;
    const consume = async () => {
      for await (const item of stream) {
        expect(item).toBeDefined();
      }
    };

    await expect(consume()).rejects.toThrow(message);
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].errorInfo).toMatchObject({ message });
    expect(parent.end).not.toHaveBeenCalled();
  });

  it("ends the trace it created when the call fails", async () => {
    const trace = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn(() => trace) };
    const message = `boom_${crypto.randomUUID()}`;
    const failCompletion = async (params: unknown) => {
      void params;
      throw new Error(message);
    };
    const tracked = trackOpenAI(
      { chat: { completions: { create: failCompletion } } },
      { client: client as unknown as Opik }
    );

    await expect(
      tracked.chat.completions.create({
        model: "gpt-5.5",
        messages: [{ role: "user", content: "hi" }],
      })
    ).rejects.toThrow(message);

    expect(client.trace).toHaveBeenCalledTimes(1);
    expect(trace.span.mock.calls[0][0].errorInfo.message).toBe(message);
    expect(trace.end).toHaveBeenCalledTimes(1);
  });
});

const messages: OpenAI.Chat.Completions.ChatCompletionMessageParam[] = [
  { role: "user", content: "hi" },
];
const usage = { prompt_tokens: 3, completion_tokens: 5, total_tokens: 8 };

const trackedClient = (body: string, contentType: string, status = 200) => {
  const requestId = `req_${crypto.randomUUID()}`;
  const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
  const client = { flush: vi.fn(), trace: vi.fn() };
  const openai = new OpenAI({
    apiKey: "test",
    maxRetries: 0,
    fetch: async () =>
      new Response(body, {
        status,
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

describe("trackOpenAI withResponse", () => {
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

describe("trackOpenAI stream helpers", () => {
  const sseClient = (events: unknown[]) =>
    trackedClient(
      events
        .map((event) => `data: ${JSON.stringify(event)}\n\n`)
        .concat("data: [DONE]\n\n")
        .join(""),
      "text/event-stream"
    );

  // a chat stream as the API sends it: role first, finish_reason, then usage
  const chatEvents = (contents: string[]) => [
    {
      ...chunk({ content: "" }),
      choices: [
        {
          index: 0,
          delta: { role: "assistant", content: "" },
          finish_reason: null,
          logprobs: null,
        },
      ],
    },
    ...contents.map((content) => chunk({ content })),
    {
      ...chunk({}),
      choices: [{ index: 0, delta: {}, finish_reason: "stop", logprobs: null }],
    },
    { ...chunk({}), choices: [], usage },
  ];

  const streamChat = (tracked: OpenAI) =>
    tracked.chat.completions.stream({
      model: "gpt-5.5",
      messages,
      stream_options: { include_usage: true },
    });

  it("keeps on() and finalChatCompletion() on chat.completions.stream()", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();
    const { tracked, parent, client } = sseClient(chatEvents([first, second]));

    const stream = streamChat(tracked);
    const deltas: string[] = [];
    stream.on("content", (delta) => deltas.push(delta));
    const completion = await stream.finalChatCompletion();

    expect(stream).toBeInstanceOf(ChatCompletionStream);
    expect(deltas).toEqual([first, second]);
    expect(completion.choices[0].message.content).toBe(`${first}${second}`);
    expectOneChildSpan(parent, client, { message: `${first}${second}` });
  });

  it("traces an iterated chat.completions.stream() once", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();
    const { tracked, parent, client } = sseClient(chatEvents([first, second]));

    const stream = streamChat(tracked);
    const contents: unknown[] = [];
    for await (const item of stream) {
      contents.push(item.choices[0]?.delta.content);
    }
    const completion = await stream.finalChatCompletion();

    expect(contents).toEqual(["", first, second, undefined, undefined]);
    expect(completion.choices[0].message.content).toBe(`${first}${second}`);
    expectOneChildSpan(parent, client, { message: `${first}${second}` });
  });

  it("records the error of a failed chat.completions.stream()", async () => {
    const { tracked, parent, client } = trackedClient(
      JSON.stringify({ error: { message: "server error" } }),
      "application/json",
      500
    );

    const stream = streamChat(tracked);

    await expect(stream.finalChatCompletion()).rejects.toMatchObject({
      status: 500,
    });
    await vi.waitFor(() => expect(parent.span).toHaveBeenCalledTimes(1));
    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
      provider: "openai",
      model: "gpt-5.5",
      input: { messages },
      errorInfo: { message: "500 server error" },
    });
    expect(parent.span.mock.calls[0][0].output).toBeUndefined();
  });

  it("keeps finalResponse() on responses.stream()", async () => {
    const first = crypto.randomUUID();
    const second = crypto.randomUUID();
    const message = {
      id: "msg_1",
      type: "message",
      role: "assistant",
      status: "completed",
      content: [
        { type: "output_text", text: `${first}${second}`, annotations: [] },
      ],
    };
    const response = (status: string, output: unknown[]) => ({
      id: "resp_1",
      object: "response",
      created_at: 0,
      model: "gpt-5.5",
      status,
      output,
      usage: { input_tokens: 3, output_tokens: 5, total_tokens: 8 },
    });
    const textEvent = (sequence_number: number, delta: string) => ({
      type: "response.output_text.delta",
      sequence_number,
      item_id: "msg_1",
      output_index: 0,
      content_index: 0,
      delta,
    });
    const { tracked, parent, client } = sseClient([
      {
        type: "response.created",
        sequence_number: 0,
        response: response("in_progress", []),
      },
      {
        type: "response.output_item.added",
        sequence_number: 1,
        output_index: 0,
        item: { ...message, status: "in_progress", content: [] },
      },
      {
        type: "response.content_part.added",
        sequence_number: 2,
        item_id: "msg_1",
        output_index: 0,
        content_index: 0,
        part: { type: "output_text", text: "", annotations: [] },
      },
      textEvent(3, first),
      textEvent(4, second),
      {
        type: "response.completed",
        sequence_number: 5,
        response: response("completed", [message]),
      },
    ]);

    const stream = tracked.responses.stream({ model: "gpt-5.5", input: "hi" });
    const final = await stream.finalResponse();

    expect(stream).toBeInstanceOf(ResponseStream);
    expect(final.output).toMatchObject([message]);
    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.responses",
      provider: "openai",
      model: "gpt-5.5",
      input: { input: "hi" },
      output: { role: "assistant" },
      usage,
    });
    expect(JSON.stringify(parent.span.mock.calls[0][0].output)).toContain(
      `${first}${second}`
    );
  });
});

describe("trackOpenAI web searches", () => {
  const webSearchCall = (id: string, action: Record<string, unknown>) => ({
    id,
    type: "web_search_call",
    status: "completed",
    action,
  });
  const search = (id: string) =>
    webSearchCall(id, { type: "search", query: "weather in Paris" });
  const message = {
    id: "msg_1",
    type: "message",
    role: "assistant",
    status: "completed",
    content: [{ type: "output_text", text: "Sunny.", annotations: [] }],
  };
  const response = (
    output: unknown[],
    extra: Record<string, unknown> = {}
  ) => ({
    id: "resp_1",
    object: "response",
    created_at: 0,
    model: "gpt-5.5",
    status: "completed",
    output,
    usage: { input_tokens: 3, output_tokens: 5, total_tokens: 8 },
    ...extra,
  });
  const usageWithOneSearch = {
    prompt_tokens: 3,
    completion_tokens: 5,
    total_tokens: 8,
    "original_usage.input_tokens": 3,
    "original_usage.output_tokens": 5,
    "original_usage.total_tokens": 8,
    "original_usage.web_search_requests": 1,
  };

  it("counts only search actions of a response", async () => {
    const openPage = webSearchCall("ws_2", {
      type: "open_page",
      url: "https://example.com",
    });
    const { tracked, parent } = trackedClient(
      JSON.stringify(response([search("ws_1"), openPage, message])),
      "application/json"
    );

    await tracked.responses.create({ model: "gpt-5.5", input: "Weather?" });

    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].usage).toEqual(usageWithOneSearch);
  });

  it("counts the searches of a streamed response from its tool_usage", async () => {
    const sse = [
      {
        type: "response.created",
        sequence_number: 0,
        response: response([], { status: "in_progress", usage: null }),
      },
      {
        type: "response.completed",
        sequence_number: 1,
        response: response([search("ws_1"), search("ws_2"), message], {
          tool_usage: { web_search: { num_requests: 1 } },
        }),
      },
    ]
      .map((event) => `data: ${JSON.stringify(event)}\n\n`)
      .concat("data: [DONE]\n\n")
      .join("");
    const { tracked, parent } = trackedClient(sse, "text/event-stream");

    const stream = await tracked.responses.create({
      model: "gpt-5.5",
      input: "Weather?",
      stream: true,
    });
    for await (const event of stream) {
      expect(event).toBeDefined();
    }

    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].usage).toEqual(usageWithOneSearch);
  });
});

describe("trackOpenAI runTools", () => {
  const toolCall = {
    id: "call_1",
    type: "function" as const,
    function: { name: "getWeather", arguments: '{"city":"Paris"}' },
  };
  const toolCallMessage = {
    role: "assistant",
    content: null,
    refusal: null,
    tool_calls: [toolCall],
  };
  const answer = "Sunny in Paris";
  const secondUsage = {
    prompt_tokens: 13,
    completion_tokens: 4,
    total_tokens: 17,
  };
  const completion = (
    message: Record<string, unknown>,
    completionUsage: typeof usage
  ) => ({
    id: "chatcmpl-1",
    object: "chat.completion",
    created: 0,
    model: "gpt-5.5",
    choices: [{ index: 0, message, finish_reason: "stop", logprobs: null }],
    usage: completionUsage,
  });
  const tools: RunnableToolFunctionWithParse<{ city: string }>[] = [
    {
      type: "function",
      function: {
        name: "getWeather",
        description: "Weather in a city",
        parameters: {
          type: "object",
          properties: { city: { type: "string" } },
        },
        function: ({ city }: { city: string }) => `sunny in ${city}`,
        parse: JSON.parse,
      },
    },
  ];
  const toolResult = {
    role: "tool",
    tool_call_id: "call_1",
    content: "sunny in Paris",
  };

  // one response per model call, in order
  const runToolsClient = (responses: Response[]) => {
    const trace = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn(() => trace) };
    const openai = new OpenAI({
      apiKey: "test",
      maxRetries: 0,
      fetch: async () => responses.shift() as Response,
    });
    const tracked = trackOpenAI(openai, {
      client: client as unknown as Opik,
    });
    return { tracked, trace, client };
  };

  const json = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), {
      status,
      headers: { "content-type": "application/json" },
    });

  it("logs a span for each model call and ends the trace with the answer", async () => {
    const { tracked, trace, client } = runToolsClient([
      json(completion(toolCallMessage, usage)),
      json(
        completion(
          { role: "assistant", content: answer, refusal: null },
          secondUsage
        )
      ),
    ]);

    const runner = tracked.chat.completions.runTools({
      model: "gpt-5.5",
      messages,
      tools,
    });

    expect(await runner.finalContent()).toBe(answer);
    await vi.waitFor(() => expect(trace.update).toHaveBeenCalledTimes(1));
    expect(client.trace).toHaveBeenCalledTimes(1);
    expect(trace.span).toHaveBeenCalledTimes(2);
    expect(trace.span.mock.calls[0][0]).toMatchObject({
      name: "OpenAI.chat",
      type: "llm",
      model: "gpt-5.5",
      input: { messages },
      output: { tool_calls: [toolCall] },
      usage,
    });
    expect(trace.span.mock.calls[1][0]).toMatchObject({
      input: {
        messages: [...messages, { tool_calls: [toolCall] }, toolResult],
      },
      output: { content: answer },
      usage: secondUsage,
    });
    expect(trace.update.mock.calls[0][0]).toMatchObject({
      output: { content: answer },
      endTime: expect.any(Date),
    });
  });

  it("starts the next model span after the tool has run", async () => {
    const { tracked, trace } = runToolsClient([
      json(completion(toolCallMessage, usage)),
      json(
        completion(
          { role: "assistant", content: answer, refusal: null },
          secondUsage
        )
      ),
    ]);
    let toolDoneAt = 0;
    const slowTools = [
      {
        ...tools[0],
        function: {
          ...tools[0].function,
          function: async ({ city }: { city: string }) => {
            await new Promise((resolve) => setTimeout(resolve, 30));
            toolDoneAt = Date.now();
            return `sunny in ${city}`;
          },
        },
      },
    ];

    const runner = tracked.chat.completions.runTools({
      model: "gpt-5.5",
      messages,
      tools: slowTools,
    });
    await runner.finalContent();
    await vi.waitFor(() => expect(trace.update).toHaveBeenCalledTimes(1));

    const secondStart = trace.span.mock.calls[1][0].startTime as Date;
    expect(secondStart.getTime()).toBeGreaterThanOrEqual(toolDoneAt);
  });

  it("logs one span per model call of a streamed run", async () => {
    const sse = (chunks: unknown[]) =>
      new Response(
        chunks
          .map((item) => `data: ${JSON.stringify(item)}\n\n`)
          .concat("data: [DONE]\n\n")
          .join(""),
        { headers: { "content-type": "text/event-stream" } }
      );
    // the first chunk of each call carries the role
    const roleChunk = (delta: Parameters<typeof chunk>[0]) => {
      const first = chunk(delta);
      return {
        ...first,
        choices: [
          { ...first.choices[0], delta: { role: "assistant", ...delta } },
        ],
      };
    };
    const finish = {
      ...chunk({}),
      choices: [{ index: 0, delta: {}, finish_reason: "stop", logprobs: null }],
    };
    const { tracked, trace } = runToolsClient([
      sse([roleChunk({ tool_calls: [{ index: 0, ...toolCall }] }), finish]),
      sse([
        roleChunk({ content: "Sunny " }),
        chunk({ content: "in Paris" }),
        finish,
      ]),
    ]);

    const runner = tracked.chat.completions.runTools({
      model: "gpt-5.5",
      messages,
      tools,
      stream: true,
    });
    for await (const item of runner) {
      expect(item.object).toBe("chat.completion.chunk");
    }

    await vi.waitFor(() => expect(trace.update).toHaveBeenCalledTimes(1));
    expect(trace.span).toHaveBeenCalledTimes(2);
    expect(trace.span.mock.calls[0][0]).toMatchObject({
      input: { messages },
      output: { tool_calls: [toolCall] },
    });
    expect(trace.span.mock.calls[1][0]).toMatchObject({
      output: { content: answer },
    });
    expect(trace.update.mock.calls[0][0]).toMatchObject({
      output: { content: answer },
    });
  });

  it("records the error and ends the trace when a model call fails", async () => {
    const { tracked, trace } = runToolsClient([
      json(completion(toolCallMessage, usage)),
      json({ error: { message: "server error" } }, 500),
    ]);

    const runner = tracked.chat.completions.runTools({
      model: "gpt-5.5",
      messages,
      tools,
    });

    await expect(runner.finalContent()).rejects.toMatchObject({
      status: 500,
    });
    await vi.waitFor(() => expect(trace.end).toHaveBeenCalledTimes(1));
    expect(trace.span).toHaveBeenCalledTimes(2);
    expect(trace.span.mock.calls[1][0]).toMatchObject({
      errorInfo: { message: "500 server error" },
    });
    expect(trace.update).not.toHaveBeenCalled();
  });
});
