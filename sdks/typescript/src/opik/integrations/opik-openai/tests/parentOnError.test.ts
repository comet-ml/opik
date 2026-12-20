import OpenAI from "openai";
import type { Opik } from "opik";
import { describe, expect, it, vi } from "vitest";
import { trackOpenAI } from "../src";

type FakeCreate = (params: unknown) => unknown;

const setup = (create: FakeCreate, withParent: boolean) => {
  const trace = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
  const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
  const client = {
    flush: vi.fn(),
    trace: vi.fn(() => trace),
  } as unknown as Opik;
  const tracked = trackOpenAI(
    { chat: { completions: { create } } },
    withParent ? { parent: parent as never, client } : { client },
  );

  return {
    tracked,
    client,
    parent,
    // the object the error span is recorded on, and that must or must not be ended
    root: withParent ? parent : trace,
  };
};

const request = {
  model: "gpt-5.5",
  messages: [{ role: "user" as const, content: "hi" }],
};

const failures: Record<string, (error: Error) => FakeCreate> = {
  "a rejected promise": (error) => async (params) => {
    void params;
    throw error;
  },
  "a synchronous throw": (error) => (params) => {
    void params;
    throw error;
  },
};

const callAndExpectFailure = async (
  tracked: ReturnType<typeof setup>["tracked"],
  error: Error,
) => {
  await expect(
    Promise.resolve().then(() => tracked.chat.completions.create(request)),
  ).rejects.toBe(error);
};

describe.each(Object.entries(failures))(
  "trackOpenAI with %s",
  (_name, fail) => {
    it("records the error on a user-provided parent without ending it", async () => {
      const error = new Error(`boom_${crypto.randomUUID()}`);
      const { tracked, client, parent } = setup(fail(error), true);

      await callAndExpectFailure(tracked, error);

      expect(client.trace).not.toHaveBeenCalled();
      expect(parent.span).toHaveBeenCalledTimes(1);
      expect(parent.span.mock.calls[0][0].errorInfo.message).toBe(
        error.message,
      );
      expect(parent.end).not.toHaveBeenCalled();
    });

    it("ends the trace it created when there is no user-provided parent", async () => {
      const error = new Error(`boom_${crypto.randomUUID()}`);
      const { tracked, root } = setup(fail(error), false);

      await callAndExpectFailure(tracked, error);

      expect(root.span).toHaveBeenCalledTimes(1);
      expect(root.span.mock.calls[0][0].errorInfo.message).toBe(error.message);
      expect(root.end).toHaveBeenCalledTimes(1);
    });
  },
);

const consume = async (stream: unknown) => {
  for await (const item of stream as AsyncIterable<unknown>) {
    expect(item).toBeDefined();
  }
};

describe("trackOpenAI stream that fails", () => {
  const failingStream = (message: string) => async (params: unknown) => {
    void params;
    return (async function* () {
      yield { choices: [{ index: 0, delta: { content: "partial" } }] };
      throw new Error(message);
    })();
  };

  it("records the stream error on a user-provided parent without ending it", async () => {
    const message = `reset_${crypto.randomUUID()}`;
    const { tracked, client, parent } = setup(failingStream(message), true);

    const stream = await tracked.chat.completions.create({
      ...request,
      stream: true,
    });

    await expect(consume(stream)).rejects.toThrow(message);
    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.span.mock.calls[0][0].errorInfo).toMatchObject({ message });
    expect(parent.end).not.toHaveBeenCalled();
  });

  it("ends the trace it created when the stream fails and there is no user-provided parent", async () => {
    const message = `reset_${crypto.randomUUID()}`;
    const { tracked, root } = setup(failingStream(message), false);

    const stream = await tracked.chat.completions.create({
      ...request,
      stream: true,
    });

    await expect(consume(stream)).rejects.toThrow(message);
    expect(root.span).toHaveBeenCalledTimes(1);
    expect(root.span.mock.calls[0][0].errorInfo).toMatchObject({ message });
    expect(root.end).toHaveBeenCalledTimes(1);
  });
});

describe("trackOpenAI chat.completions.stream() that fails", () => {
  const failingClient = () =>
    new OpenAI({
      apiKey: "test",
      maxRetries: 0,
      fetch: async () =>
        new Response(JSON.stringify({ error: { message: "server error" } }), {
          status: 500,
          headers: { "content-type": "application/json" },
        }),
    });

  it("records the error on a user-provided parent without ending it", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() };
    const tracked = trackOpenAI(failingClient(), {
      parent: parent as never,
      client: client as unknown as Opik,
    });

    const stream = tracked.chat.completions.stream(request);

    await expect(stream.finalChatCompletion()).rejects.toMatchObject({
      status: 500,
    });
    await vi.waitFor(() => expect(parent.span).toHaveBeenCalledTimes(1));
    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span.mock.calls[0][0].errorInfo).toMatchObject({
      message: "500 server error",
    });
    expect(parent.end).not.toHaveBeenCalled();
  });
});
