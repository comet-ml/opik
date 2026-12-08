/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it } from "vitest";
import { trackGemini } from "../src";

const chunks = [
  { candidates: [{ content: { parts: [{ text: "Hello" }], role: "model" } }] },
  { candidates: [{ content: { parts: [{ text: " world" }], role: "model" } }] },
  {
    candidates: [{ finishReason: "STOP" }],
    usageMetadata: {
      promptTokenCount: 4,
      candidatesTokenCount: 2,
      totalTokenCount: 6,
    },
  },
];

const setup = ({
  failAfter,
  failFirstSpan = false,
}: { failAfter?: number; failFirstSpan?: boolean } = {}) => {
  const spans: Array<Record<string, any>> = [];
  const traceUpdates: Array<Record<string, any>> = [];
  const source = { closed: false };
  const sdk = {
    models: {
      // eslint-disable-next-line @typescript-eslint/no-unused-vars
      async generateContentStream(_args: unknown) {
        return (async function* () {
          try {
            for (const [index, chunk] of chunks.entries()) {
              if (index === failAfter) {
                throw new Error("stream failed");
              }
              yield chunk;
            }
          } finally {
            source.closed = true;
          }
        })();
      },
    },
  };
  const client = {
    trace() {
      return {
        span(data: Record<string, any>) {
          if (failFirstSpan && spans.length === 0) {
            spans.push({ failed: true });
            throw new Error("span failed");
          }
          spans.push(data);
          return { span() {} };
        },
        update(data: Record<string, any>) {
          traceUpdates.push(data);
        },
        end() {},
      };
    },
    flush: async () => {},
  };
  const tracked = trackGemini(sdk, { client: client as any });
  const stream = () =>
    tracked.models.generateContentStream({
      model: "gemini-test",
      contents: "test",
    }) as Promise<AsyncIterable<unknown>>;
  return { spans, traceUpdates, source, stream };
};

const firstChunkOutput = {
  candidates: [{ content: { parts: [{ text: "Hello" }], role: "model" } }],
};

describe("trackGemini stream read only in part", () => {
  it("logs the span when the caller breaks out of the loop", async () => {
    const { spans, traceUpdates, source, stream } = setup();

    for await (const chunk of await stream()) {
      expect(chunk).toBe(chunks[0]);
      break;
    }

    expect(source.closed).toBe(true);
    expect(spans).toHaveLength(1);
    expect(spans[0].output).toEqual(firstChunkOutput);
    expect(spans[0].endTime).toBeInstanceOf(Date);
    expect(spans[0].errorInfo).toBeUndefined();
    expect(traceUpdates).toHaveLength(1);
    expect(traceUpdates[0].output).toEqual(firstChunkOutput);
    expect(traceUpdates[0].endTime).toBeInstanceOf(Date);
  });

  it("logs the span when the caller's loop body throws", async () => {
    const { spans, traceUpdates, source, stream } = setup();
    const consumerError = new Error("consumer failed");

    await expect(async () => {
      for await (const chunk of await stream()) {
        expect(chunk).toBe(chunks[0]);
        throw consumerError;
      }
    }).rejects.toBe(consumerError);

    expect(source.closed).toBe(true);
    expect(spans).toHaveLength(1);
    expect(spans[0].output).toEqual(firstChunkOutput);
    expect(spans[0].errorInfo).toBeUndefined();
    expect(traceUpdates).toHaveLength(1);
    expect(traceUpdates[0].endTime).toBeInstanceOf(Date);
  });

  it("logs only the error span when the stream itself fails", async () => {
    const { spans, traceUpdates, stream } = setup({ failAfter: 1 });
    const received: unknown[] = [];

    await expect(async () => {
      for await (const chunk of await stream()) {
        received.push(chunk);
      }
    }).rejects.toThrow("stream failed");

    expect(received).toEqual([chunks[0]]);
    expect(spans).toHaveLength(1);
    expect(spans[0].errorInfo.message).toBe("stream failed");
    expect(traceUpdates).toHaveLength(0);
  });

  it("records a span failure on early exit without replacing the break", async () => {
    const { spans, traceUpdates, source, stream } = setup({
      failFirstSpan: true,
    });

    for await (const chunk of await stream()) {
      expect(chunk).toBe(chunks[0]);
      break;
    }

    expect(source.closed).toBe(true);
    expect(spans).toHaveLength(2);
    expect(spans[1].errorInfo.message).toBe("span failed");
    expect(traceUpdates).toHaveLength(0);
  });

  it("still throws a span failure after a full read", async () => {
    const { spans, stream } = setup({ failFirstSpan: true });

    await expect(async () => {
      for await (const chunk of await stream()) {
        expect(chunk).toBeDefined();
      }
    }).rejects.toThrow("span failed");

    expect(spans).toHaveLength(2);
    expect(spans[1].errorInfo.message).toBe("span failed");
  });
});
