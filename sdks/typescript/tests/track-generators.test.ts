import { getTrackOpikClient } from "@/decorators/track";
import { track } from "opik";
import { MockInstance } from "vitest";
import { logger } from "@/utils/logger";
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
  const sentSpan = (name: string) => sentSpans().find((s) => s.name === name);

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
    expect(outer).toBeDefined();
    expect(child).toBeDefined();
    expect(child!.parentSpanId).toBe(outer!.id);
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

  it("keeps next(), return() and throw() callable on the returned async generator", async () => {
    const gen = track({ name: "agen-direct" }, async function* () {
      yield 1;
      yield 2;
    });

    const it = gen();
    expect(it[Symbol.asyncIterator]()).toBe(it);
    expect(await it.next()).toEqual({ value: 1, done: false });
    expect(await it.return(undefined)).toEqual({ value: undefined, done: true });
    await client.flush();

    expect(sentSpan("agen-direct")?.output).toEqual({ result: [1] });
  });

  it("keeps next() callable on the returned sync generator", async () => {
    const gen = track({ name: "sgen-direct" }, function* () {
      yield "a";
    });

    const it = gen();
    expect(it[Symbol.iterator]()).toBe(it);
    expect(it.next()).toEqual({ value: "a", done: false });
    expect(it.next()).toEqual({ value: undefined, done: true });
  });

  it("finishes the stream normally and still closes the span when enrichSpan throws", async () => {
    const warn = vi.spyOn(logger, "warn").mockImplementation(() => undefined);
    const gen = track(
      {
        name: "agen-enrich",
        enrichSpan: () => {
          throw new Error("enrich failed");
        },
      },
      async function* () {
        yield { n: 1 };
      }
    );

    const seen: unknown[] = [];
    for await (const chunk of gen()) seen.push(chunk);
    await client.flush();

    expect(seen).toEqual([{ n: 1 }]);
    const span = sentSpan("agen-enrich");
    expect(span?.errorInfo).toBeUndefined();
    expect(span?.output).toEqual([{ n: 1 }]);
    expect(span?.endTime).toBeInstanceOf(Date);
    expect(warn).toHaveBeenCalled();
    warn.mockRestore();
  });

  it("runs the generator's cleanup inside its span when the caller stops early", async () => {
    const cleanup = track({ name: "cleanup" }, () => ({ cleaned: true }));
    let cleanedUp = false;
    const gen = track({ name: "agen-cleanup" }, async function* () {
      try {
        yield 1;
        yield 2;
      } finally {
        cleanup();
        cleanedUp = true;
      }
    });

    for await (const _ of gen()) break;
    await client.flush();

    expect(cleanedUp).toBe(true);
    const spans = sentSpans();
    const outer = spans.find((s) => s.name === "agen-cleanup");
    const child = spans.find((s) => s.name === "cleanup");
    expect(outer).toBeDefined();
    expect(child).toBeDefined();
    expect(child!.parentSpanId).toBe(outer!.id);
    expect(outer!.errorInfo).toBeUndefined();
  });

  it("records an error thrown by the generator's cleanup", async () => {
    const gen = track({ name: "agen-bad-cleanup" }, async function* () {
      try {
        yield 1;
      } finally {
        // eslint-disable-next-line no-unsafe-finally
        throw new Error("cleanup failed");
      }
    });

    await expect(async () => {
      for await (const _ of gen()) break;
    }).rejects.toThrow("cleanup failed");
    await client.flush();

    expect(sentSpan("agen-bad-cleanup")?.errorInfo?.message).toBe("cleanup failed");
  });

  it("does not record a failure when the generator recovers from an injected error", async () => {
    const gen = track({ name: "agen-recover" }, async function* () {
      try {
        yield "first";
      } catch {
        yield "recovered";
      }
    });

    const it = gen();
    await it.next();
    expect(await it.throw(new Error("injected"))).toEqual({
      value: "recovered",
      done: false,
    });
    expect(await it.next()).toEqual({ value: undefined, done: true });
    await client.flush();

    const span = sentSpan("agen-recover");
    expect(span?.errorInfo).toBeUndefined();
    expect(span?.output).toEqual({ result: ["first", "recovered"] });
  });

  it("returns an object that only claims to be a generator unchanged", () => {
    const fake = {
      [Symbol.toStringTag]: "AsyncGenerator",
      tee() {
        return [this, this];
      },
    };
    const fn = track({ name: "fake-gen" }, () => fake);
    expect(fn()).toBe(fake);
  });
});
