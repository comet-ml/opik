import { describe, expect, it, vi } from "vitest";
import type { OpikApiClientTemp } from "@/client/OpikApiClientTemp";
import { SpanBatchQueue } from "@/client/SpanBatchQueue";
import { TraceBatchQueue } from "@/client/TraceBatchQueue";
import type { SavedSpan } from "@/tracer/Span";
import type { SavedTrace } from "@/tracer/Trace";

// Queued traces and spans are sent after a delay. A caller that keeps
// changing an object it logged, such as a conversation it appends to, must
// not have those later changes sent in place of what it logged.
const api = () => ({
  traces: {
    createTraces: vi.fn().mockResolvedValue(undefined),
    updateTrace: vi.fn().mockResolvedValue(undefined),
  },
  spans: {
    createSpans: vi.fn().mockResolvedValue(undefined),
    updateSpan: vi.fn().mockResolvedValue(undefined),
  },
  requestOptions: {},
});

const conversation = () => [{ role: "user", content: "Hello" }];
const continueConversation = (messages: Array<Record<string, string>>) => {
  messages[0].content = "changed";
  messages.push({ role: "assistant", content: "Hi" });
};

describe("TraceBatchQueue sends the values that were logged", () => {
  it("on create", async () => {
    const client = api();
    const queue = new TraceBatchQueue(
      client as unknown as OpikApiClientTemp,
      0,
    );
    const messages = conversation();
    const metadata = { turn: { index: 1 } };

    queue.create({
      id: "trace-1",
      startTime: new Date(),
      input: { messages },
      metadata,
    } as unknown as SavedTrace);
    continueConversation(messages);
    metadata.turn.index = 2;
    await queue.flush();

    const [{ traces }] = client.traces.createTraces.mock.calls[0];
    expect(traces[0].input).toEqual({ messages: conversation() });
    expect(traces[0].metadata).toEqual({ turn: { index: 1 } });
  });

  it("on update", async () => {
    const client = api();
    const queue = new TraceBatchQueue(
      client as unknown as OpikApiClientTemp,
      0,
    );
    queue.create({ id: "trace-1", startTime: new Date() } as SavedTrace);
    await queue.flush();
    const messages = conversation();

    queue.update("trace-1", { output: { messages } });
    continueConversation(messages);
    await queue.flush();

    const [, { body }] = client.traces.updateTrace.mock.calls[0];
    expect(body.output).toEqual({ messages: conversation() });
  });
});

describe("SpanBatchQueue sends the values that were logged", () => {
  it("on create", async () => {
    const client = api();
    const queue = new SpanBatchQueue(client as unknown as OpikApiClientTemp, 0);
    const messages = conversation();

    queue.create({
      id: "span-1",
      traceId: "trace-1",
      startTime: new Date(),
      input: { messages },
    } as unknown as SavedSpan);
    continueConversation(messages);
    await queue.flush();

    const [{ spans }] = client.spans.createSpans.mock.calls[0];
    expect(spans[0].input).toEqual({ messages: conversation() });
  });

  it("on an update merged into a pending create", async () => {
    const client = api();
    const queue = new SpanBatchQueue(client as unknown as OpikApiClientTemp, 0);
    const messages = conversation();

    queue.create({
      id: "span-1",
      traceId: "trace-1",
      startTime: new Date(),
    } as SavedSpan);
    queue.update("span-1", { traceId: "trace-1", output: { messages } });
    continueConversation(messages);
    await queue.flush();

    const [{ spans }] = client.spans.createSpans.mock.calls[0];
    expect(spans[0].output).toEqual({ messages: conversation() });
  });
});
