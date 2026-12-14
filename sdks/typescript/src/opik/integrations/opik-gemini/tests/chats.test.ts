/* eslint-disable @typescript-eslint/no-explicit-any */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { GoogleGenAI } from "@google/genai";
import { trackGemini } from "../src";

const reply = (text: string, extra: Record<string, unknown> = {}) => ({
  candidates: [{ content: { role: "model", parts: [{ text }] }, ...extra }],
});

const usageMetadata = {
  promptTokenCount: 3,
  candidatesTokenCount: 2,
  totalTokenCount: 5,
};

const response = {
  ...reply("Hi there", { finishReason: "STOP" }),
  usageMetadata,
  modelVersion: "gemini-2.5-flash",
};

const streamChunks = [
  reply("Hi"),
  { ...reply(" there", { finishReason: "STOP" }), usageMetadata },
];

const stubGeminiApi = () => {
  const requests: string[] = [];
  vi.stubGlobal("fetch", async (url: string | URL) => {
    requests.push(String(url));
    if (String(url).includes("alt=sse")) {
      const body = streamChunks
        .map((chunk) => `data: ${JSON.stringify(chunk)}\n\n`)
        .join("");
      return new Response(body, {
        headers: { "content-type": "text/event-stream" },
      });
    }
    return new Response(JSON.stringify(response), {
      headers: { "content-type": "application/json" },
    });
  });
  return requests;
};

const createParent = () => {
  const spans: Array<Record<string, any>> = [];
  const updates: Array<Record<string, any>> = [];
  return {
    spans,
    updates,
    parent: {
      span(data: Record<string, any>) {
        spans.push(data);
        return { span() {} };
      },
      update(data: Record<string, any>) {
        updates.push(data);
      },
      end() {},
    },
  };
};

const createClient = () => {
  const traces: Array<ReturnType<typeof createParent>> = [];
  const client = {
    trace() {
      const trace = createParent();
      traces.push(trace);
      return trace.parent;
    },
    flush: async () => {},
  };
  return { traces, client };
};

const userTurn = (text: string) => ({ role: "user", parts: [{ text }] });

describe("trackGemini chats", () => {
  beforeEach(() => {
    stubGeminiApi();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("does not log a trace when a chat is created", () => {
    const { traces, client } = createClient();
    const ai = trackGemini(new GoogleGenAI({ apiKey: "test" }), {
      client: client as any,
    });

    ai.chats.create({ model: "gemini-2.5-flash" });

    expect(traces).toHaveLength(0);
  });

  it("logs an LLM span for each message sent with sendMessage", async () => {
    const { traces, client } = createClient();
    const ai = trackGemini(new GoogleGenAI({ apiKey: "test" }), {
      client: client as any,
    });
    const chat = ai.chats.create({ model: "gemini-2.5-flash" });

    const first = await chat.sendMessage({ message: "Hello" });
    await chat.sendMessage({ message: "Again" });

    expect(first.text).toBe("Hi there");
    expect(chat.getHistory()).toHaveLength(4);
    expect(traces).toHaveLength(2);

    const [firstSpan] = traces[0].spans;
    expect(traces[0].spans).toHaveLength(1);
    expect(firstSpan.type).toBe("llm");
    expect(firstSpan.model).toBe("gemini-2.5-flash");
    expect(firstSpan.input.contents).toEqual([userTurn("Hello")]);
    expect(firstSpan.output).toEqual({ candidates: response.candidates });
    expect(firstSpan.usage).toMatchObject({
      prompt_tokens: 3,
      completion_tokens: 2,
      total_tokens: 5,
    });
    expect(traces[0].updates.at(-1)?.output).toEqual({
      candidates: response.candidates,
    });

    const [secondSpan] = traces[1].spans;
    expect(secondSpan.input.contents).toEqual([
      userTurn("Hello"),
      response.candidates[0].content,
      userTurn("Again"),
    ]);
  });

  it("logs an LLM span for a message sent with sendMessageStream", async () => {
    const { traces, client } = createClient();
    const ai = trackGemini(new GoogleGenAI({ apiKey: "test" }), {
      client: client as any,
    });
    const chat = ai.chats.create({ model: "gemini-2.5-flash" });

    let text = "";
    for await (const chunk of await chat.sendMessageStream({
      message: "Hello",
    })) {
      text += chunk.text;
    }

    expect(text).toBe("Hi there");
    // The chat records each streamed chunk as a model turn.
    expect(chat.getHistory()).toEqual([
      userTurn("Hello"),
      ...streamChunks.map((chunk) => chunk.candidates[0].content),
    ]);
    expect(traces).toHaveLength(1);
    expect(traces[0].spans).toHaveLength(1);

    const [span] = traces[0].spans;
    expect(span.type).toBe("llm");
    expect(span.input.contents).toEqual([userTurn("Hello")]);
    expect(span.output.candidates[0].content.parts).toEqual([
      { text: "Hi there" },
    ]);
    expect(span.usage).toMatchObject({ total_tokens: 5 });
  });

  it("logs chat messages under a user-provided parent", async () => {
    const { traces, client } = createClient();
    const { spans, parent } = createParent();
    const ai = trackGemini(new GoogleGenAI({ apiKey: "test" }), {
      client: client as any,
      parent: parent as any,
    });
    const chat = ai.chats.create({ model: "gemini-2.5-flash" });

    await chat.sendMessage({ message: "Hello" });

    expect(traces).toHaveLength(0);
    expect(spans).toHaveLength(1);
    expect(spans[0].input.contents).toEqual([userTurn("Hello")]);
  });
});
