/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from "vitest";
import { trackGemini } from "../src";

const tracer = () => ({
  span: vi.fn(() => ({ span: vi.fn() })),
  update: vi.fn(),
  end: vi.fn(),
});

const failingSdk = (message: string) => ({
  models: {
    // eslint-disable-next-line @typescript-eslint/no-unused-vars
    async generateContent(_args: unknown) {
      throw new Error(message);
    },
    // eslint-disable-next-line @typescript-eslint/no-unused-vars
    async generateContentStream(_args: unknown) {
      return (async function* () {
        yield {
          candidates: [{ content: { parts: [{ text: "Hi" }], role: "model" } }],
        };
        throw new Error(message);
      })();
    },
  },
});

const request = { model: "gemini-test", contents: "test" };

describe("trackGemini failed call", () => {
  it("leaves a parent passed in open", async () => {
    const message = `boom_${crypto.randomUUID()}`;
    const parent = tracer();
    const client = { trace: vi.fn(), flush: async () => {} };
    const tracked = trackGemini(failingSdk(message), {
      parent: parent as any,
      client: client as any,
    });

    await expect(tracked.models.generateContent(request)).rejects.toThrow(
      message
    );

    expect(client.trace).not.toHaveBeenCalled();
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect((parent.span.mock.calls[0] as any[])[0].errorInfo.message).toBe(
      message
    );
    // the parent belongs to the caller, who ends it
    expect(parent.end).not.toHaveBeenCalled();
  });

  it("leaves a parent passed in open when its stream fails", async () => {
    const message = `reset_${crypto.randomUUID()}`;
    const parent = tracer();
    const client = { trace: vi.fn(), flush: async () => {} };
    const tracked = trackGemini(failingSdk(message), {
      parent: parent as any,
      client: client as any,
    });

    const stream = (await tracked.models.generateContentStream(
      request
    )) as AsyncIterable<unknown>;
    const consume = async () => {
      for await (const chunk of stream) {
        expect(chunk).toBeDefined();
      }
    };

    await expect(consume()).rejects.toThrow(message);
    expect(parent.span).toHaveBeenCalledTimes(1);
    expect(parent.end).not.toHaveBeenCalled();
  });

  it("ends the trace it created", async () => {
    const message = `boom_${crypto.randomUUID()}`;
    const trace = tracer();
    const client = { trace: vi.fn(() => trace), flush: async () => {} };
    const tracked = trackGemini(failingSdk(message), { client: client as any });

    await expect(tracked.models.generateContent(request)).rejects.toThrow(
      message
    );

    expect(client.trace).toHaveBeenCalledTimes(1);
    expect(trace.end).toHaveBeenCalledTimes(1);
  });
});
