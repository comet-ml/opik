import { getTrackOpikClient } from "@/decorators/track";
import { track } from "opik";
import { MockInstance } from "vitest";
import { mockAPIFunction } from "./mockUtils";

describe("track() with generators", () => {
  let client: ReturnType<typeof getTrackOpikClient>;
  let createSpansSpy: MockInstance;
  let createTracesSpy: MockInstance;
  let updateSpansSpy: MockInstance;
  let updateTracesSpy: MockInstance;

  beforeEach(() => {
    client = getTrackOpikClient();
    createSpansSpy = vi
      .spyOn(client.api.spans, "createSpans")
      .mockImplementation(mockAPIFunction);
    createTracesSpy = vi
      .spyOn(client.api.traces, "createTraces")
      .mockImplementation(mockAPIFunction);
    updateSpansSpy = vi
      .spyOn(client.api.spans, "updateSpan")
      .mockImplementation(mockAPIFunction);
    updateTracesSpy = vi
      .spyOn(client.api.traces, "updateTrace")
      .mockImplementation(mockAPIFunction);
  });

  afterEach(() => {
    createSpansSpy.mockRestore();
    createTracesSpy.mockRestore();
    updateSpansSpy.mockRestore();
    updateTracesSpy.mockRestore();
  });

  const sentSpans = () =>
    createSpansSpy.mock.calls.flatMap((c) => c?.[0]?.spans ?? []);

  it("records the yielded chunks of an async generator as the span output", async () => {
    const gen = track({ name: "agen" }, async function* () {
      yield { n: 1 };
      yield { n: 2 };
    });

    const seen: unknown[] = [];
    for await (const chunk of gen()) seen.push(chunk);
    await client.flush();

    expect(seen).toEqual([{ n: 1 }, { n: 2 }]);
    expect(sentSpans()[0]?.output).toEqual([{ n: 1 }, { n: 2 }]);
  });

  it("records an error thrown mid-stream and re-throws it", async () => {
    const gen = track({ name: "agen-fail" }, async function* () {
      yield { n: 1 };
      throw new Error("mid-stream boom");
    });

    await expect(async () => {
      for await (const _ of gen()) void _;
    }).rejects.toThrow("mid-stream boom");
    await client.flush();

    expect(sentSpans()[0]?.errorInfo?.message).toBe("mid-stream boom");
  });

  it("records the chunks of a sync generator", async () => {
    const gen = track({ name: "sgen" }, function* () {
      yield "a";
      yield "b";
    });

    expect([...gen()]).toEqual(["a", "b"]);
    await client.flush();

    expect(sentSpans()[0]?.output).toEqual({ result: ["a", "b"] });
  });

  it("keeps what streamed so far when the caller stops early", async () => {
    const gen = track({ name: "agen-break" }, async function* () {
      yield { n: 1 };
      yield { n: 2 };
      yield { n: 3 };
    });

    for await (const chunk of gen()) {
      if ((chunk as { n: number }).n === 2) break;
    }
    await client.flush();

    expect(sentSpans()[0]?.output).toEqual([{ n: 1 }, { n: 2 }]);
  });

  it("attaches nested tracked calls in the generator body as children", async () => {
    const inner = track({ name: "inner" }, () => ({ ok: true }));
    const gen = track({ name: "outer-gen" }, async function* () {
      yield inner();
    });

    for await (const _ of gen()) void _;
    await client.flush();

    const spans = sentSpans();
    const outer = spans.find((s) => s.name === "outer-gen");
    const child = spans.find((s) => s.name === "inner");
    expect(child?.parentSpanId).toBe(outer?.id);
  });

  it("still returns an array unchanged (arrays are not treated as streams)", async () => {
    const fn = track({ name: "arr" }, () => [{ a: 1 }]);
    const out = fn();
    await client.flush();

    expect(Array.isArray(out)).toBe(true);
    expect(sentSpans()[0]?.output).toEqual([{ a: 1 }]);
  });

  it("returns a ReadableStream unchanged instead of wrapping it", () => {
    const fn = track({ name: "rs" }, () =>
      new ReadableStream({
        start(c) {
          c.enqueue("x");
          c.close();
        },
      })
    );
    expect(fn()).toBeInstanceOf(ReadableStream);
  });

  it("returns an async-iterable object with its own methods unchanged", () => {
    class SdkStream {
      controller = new AbortController();
      async *[Symbol.asyncIterator]() {
        yield 1;
      }
      tee() {
        return [this, this];
      }
    }
    const stream = new SdkStream();
    const fn = track({ name: "sdk-stream" }, () => stream);
    expect(fn()).toBe(stream);
  });
});
