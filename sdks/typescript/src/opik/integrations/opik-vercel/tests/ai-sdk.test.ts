import { trace } from "@opentelemetry/api";
import { getNodeAutoInstrumentations } from "@opentelemetry/auto-instrumentations-node";
import { NodeSDK } from "@opentelemetry/sdk-node";
import { generateText, generateObject, stepCountIs, tool } from "ai";
import { MockLanguageModelV3 } from "ai/test";
import type { LanguageModelV2ToolCall } from "@ai-sdk/provider";
import { Opik } from "opik";
import { OpikExporter } from "../src/exporter";
import { MockInstance } from "vitest";
import { z } from "zod";
import { mockAPIFunction } from "./mockUtils";

describe("Opik - Vercel AI SDK integration", () => {
  let client: Opik;
  let sdk: NodeSDK;
  let createSpansSpy: MockInstance<typeof client.api.spans.createSpans>;
  let updateSpansSpy: MockInstance<typeof client.api.spans.updateSpan>;
  let createTracesSpy: MockInstance<typeof client.api.traces.createTraces>;
  let updateTracesSpy: MockInstance<typeof client.api.traces.updateTrace>;

  beforeEach(() => {
    // Important! It resets the SDK to its default state
    trace.disable();

    client = new Opik({
      projectName: "opik-sdk-typescript",
    });
    sdk = new NodeSDK({
      traceExporter: new OpikExporter({ client }),
      instrumentations: [getNodeAutoInstrumentations()],
    });

    createSpansSpy = vi
      .spyOn(client.api.spans, "createSpans")
      .mockImplementation(mockAPIFunction as never);

    updateSpansSpy = vi
      .spyOn(client.api.spans, "updateSpan")
      .mockImplementation(mockAPIFunction as never);

    createTracesSpy = vi
      .spyOn(client.api.traces, "createTraces")
      .mockImplementation(mockAPIFunction as never);

    updateTracesSpy = vi
      .spyOn(client.api.traces, "updateTrace")
      .mockImplementation(mockAPIFunction as never);

    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();

    createSpansSpy.mockRestore();
    createTracesSpy.mockRestore();
    updateSpansSpy.mockRestore();
    updateTracesSpy.mockRestore();
  });

  it("generateText", async () => {
    const input = "Hello, test!";
    const output = "Hello, world!";
    const traceName = "trace-name-example";

    sdk.start();

    const { text } = await generateText({
      model: new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: { total: 10, noCache: undefined, cacheRead: undefined, cacheWrite: undefined },
            outputTokens: { total: 20, text: undefined, reasoning: undefined },
          },
          content: [{ type: "text", text: output }],
          warnings: [],
        },
      }),
      prompt: input,
      experimental_telemetry: OpikExporter.getSettings({
        name: traceName,
      }),
    });

    await sdk.shutdown();

    expect(createTracesSpy).toHaveBeenCalledTimes(1);
    expect(createSpansSpy).toHaveBeenCalledTimes(1);
    expect(updateSpansSpy).toHaveBeenCalledTimes(0);
    expect(updateTracesSpy).toHaveBeenCalledTimes(0);

    const trace = createTracesSpy.mock.calls[0][0].traces[0];
    expect(trace).toMatchObject({
      input: { prompt: input },
      metadata: {},
      name: traceName,
      output: { text },
      projectName: "opik-sdk-typescript",
    });
    // Token usage lives only on the LLM span, never on the trace.
    expect((trace as { usage?: unknown }).usage).toBeUndefined();

    const spans = createSpansSpy.mock.calls.flatMap((call) => call[0].spans);
    expect(
      spans.some(
        (span) =>
          span.type === "llm" &&
          span.usage?.prompt_tokens === 10 &&
          span.usage?.completion_tokens === 20 &&
          span.usage?.total_tokens === 30
      )
    ).toBe(true);
  });

  it("generateText with tools", async () => {
    const traceName = "trace-name-example";

    sdk.start();

    const calculator = tool({
      description: "calculate the sum of two numbers",
      inputSchema: z.object({ a: z.number(), b: z.number() }),
      execute: async ({ a, b }: { a: number; b: number }) => a + b,
    });

    const toolCallContent: LanguageModelV2ToolCall = {
      type: "tool-call",
      toolCallId: "1",
      toolName: "calculator",
      input: JSON.stringify({ a: 2, b: 4 }),
    };

    const response = await generateText({
      model: new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "tool-calls", raw: "tool_calls" },
          usage: {
            inputTokens: { total: 10, noCache: undefined, cacheRead: undefined, cacheWrite: undefined },
            outputTokens: { total: 20, text: undefined, reasoning: undefined },
          },
          content: [toolCallContent],
          warnings: [],
        },
      }),
      messages: [
        {
          role: "user",
          content: "How much is 2 + 4?",
        },
      ],
      tools: { calculator },
      experimental_telemetry: OpikExporter.getSettings({
        name: traceName,
      }),
    });

    let result = "";
    if (response.toolCalls && response.toolCalls.length > 0) {
      const [toolCall] = response.toolCalls;
      if (toolCall.type === "tool-call" && calculator.execute) {
        const toolResult = await calculator.execute(
          toolCall.input as { a: number; b: number },
          {
            toolCallId: toolCall.toolCallId,
            messages: [
              {
                role: "user",
                content: "How much is 2 + 4?",
              },
            ],
          }
        );
        result = String(toolResult);
      }
    }

    await sdk.shutdown();

    expect(result).toBe("6");
    expect(createTracesSpy).toHaveBeenCalledTimes(1);
    expect(createSpansSpy).toHaveBeenCalledTimes(1);
    expect(updateSpansSpy).toHaveBeenCalledTimes(0);
    expect(updateTracesSpy).toHaveBeenCalledTimes(0);
    expect(createTracesSpy.mock.calls[0][0]).toMatchObject({
      traces: [
        {
          input: {
            messages: [
              {
                role: "user",
                content: "How much is 2 + 4?",
              },
            ],
          },
          metadata: {},
          name: traceName,
          // @todo: if possible implement testing telemetry for tool calls
          output: {},
          projectName: "opik-sdk-typescript",
        },
      ],
    });
  });

  it("generateText with threadId from constructor", async () => {
    const input = "Hello, test!";
    const output = "Hello, world!";
    const traceName = "trace-with-thread-id";
    const threadId = "thread-123";

    // Important! Reset SDK
    trace.disable();

    // Create new client and SDK with threadId
    const clientWithThreadId = new Opik({
      projectName: "opik-sdk-typescript",
    });
    const sdkWithThreadId = new NodeSDK({
      traceExporter: new OpikExporter({ client: clientWithThreadId, threadId }),
      instrumentations: [getNodeAutoInstrumentations()],
    });

    const createTracesSpyWithThreadId = vi
      .spyOn(clientWithThreadId.api.traces, "createTraces")
      .mockImplementation(mockAPIFunction as never);

    const createSpansSpyWithThreadId = vi
      .spyOn(clientWithThreadId.api.spans, "createSpans")
      .mockImplementation(mockAPIFunction as never);

    sdkWithThreadId.start();

    await generateText({
      model: new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: { total: 10, noCache: undefined, cacheRead: undefined, cacheWrite: undefined },
            outputTokens: { total: 20, text: undefined, reasoning: undefined },
          },
          content: [{ type: "text", text: output }],
          warnings: [],
        },
      }),
      prompt: input,
      experimental_telemetry: OpikExporter.getSettings({
        name: traceName,
      }),
    });

    await sdkWithThreadId.shutdown();

    expect(createTracesSpyWithThreadId).toHaveBeenCalledTimes(1);
    expect(createSpansSpyWithThreadId).toHaveBeenCalledTimes(1);
    expect(createTracesSpyWithThreadId.mock.calls[0][0]).toMatchObject({
      traces: [
        {
          input: {
            prompt: input,
          },
          metadata: {},
          name: traceName,
          output: { text: output },
          projectName: "opik-sdk-typescript",
          threadId: threadId,
        },
      ],
    });

    createTracesSpyWithThreadId.mockRestore();
    createSpansSpyWithThreadId.mockRestore();
  });

  it("generateText with threadId from telemetry metadata", async () => {
    const input = "Hello, test!";
    const output = "Hello, world!";
    const traceName = "trace-with-thread-id-metadata";
    const threadId = "thread-456";

    sdk.start();

    await generateText({
      model: new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: { total: 10, noCache: undefined, cacheRead: undefined, cacheWrite: undefined },
            outputTokens: { total: 20, text: undefined, reasoning: undefined },
          },
          content: [{ type: "text", text: output }],
          warnings: [],
        },
      }),
      prompt: input,
      experimental_telemetry: OpikExporter.getSettings({
        name: traceName,
        metadata: {
          threadId: threadId,
        },
      }),
    });

    await sdk.shutdown();

    expect(createTracesSpy).toHaveBeenCalled();
    const lastCall = createTracesSpy.mock.calls[createTracesSpy.mock.calls.length - 1];
    expect(lastCall[0]).toMatchObject({
      traces: [
        {
          input: {
            prompt: input,
          },
          metadata: {},
          name: traceName,
          output: { text: output },
          projectName: "opik-sdk-typescript",
          threadId: threadId,
        },
      ],
    });
  });

  it("generateText with threadId from telemetry metadata overrides constructor threadId", async () => {
    const input = "Hello, test!";
    const output = "Hello, world!";
    const traceName = "trace-with-thread-id-override";
    const constructorThreadId = "thread-constructor";
    const metadataThreadId = "thread-metadata";

    // Important! Reset SDK
    trace.disable();

    // Create new client and SDK with threadId in constructor
    const clientWithThreadId = new Opik({
      projectName: "opik-sdk-typescript",
    });
    const sdkWithThreadId = new NodeSDK({
      traceExporter: new OpikExporter({
        client: clientWithThreadId,
        threadId: constructorThreadId,
      }),
      instrumentations: [getNodeAutoInstrumentations()],
    });

    const createTracesSpyWithThreadId = vi
      .spyOn(clientWithThreadId.api.traces, "createTraces")
      .mockImplementation(mockAPIFunction as never);

    const createSpansSpyWithThreadId = vi
      .spyOn(clientWithThreadId.api.spans, "createSpans")
      .mockImplementation(mockAPIFunction as never);

    sdkWithThreadId.start();

    await generateText({
      model: new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: { total: 10, noCache: undefined, cacheRead: undefined, cacheWrite: undefined },
            outputTokens: { total: 20, text: undefined, reasoning: undefined },
          },
          content: [{ type: "text", text: output }],
          warnings: [],
        },
      }),
      prompt: input,
      experimental_telemetry: OpikExporter.getSettings({
        name: traceName,
        metadata: {
          threadId: metadataThreadId,
        },
      }),
    });

    await sdkWithThreadId.shutdown();

    expect(createTracesSpyWithThreadId).toHaveBeenCalledTimes(1);
    expect(createSpansSpyWithThreadId).toHaveBeenCalledTimes(1);
    expect(createTracesSpyWithThreadId.mock.calls[0][0]).toMatchObject({
      traces: [
        {
          input: {
            prompt: input,
          },
          metadata: {},
          name: traceName,
          output: { text: output },
          projectName: "opik-sdk-typescript",
          threadId: metadataThreadId, // Should use metadata threadId, not constructor
        },
      ],
    });

    createTracesSpyWithThreadId.mockRestore();
    createSpansSpyWithThreadId.mockRestore();
  });

  it("generateText with error captures errorInfo", async () => {
    const input = "Hello, test!";
    const traceName = "trace-with-error";
    const errorMessage = "Schema validation failed";

    sdk.start();

    try {
      await generateText({
        model: new MockLanguageModelV3({
          doGenerate: async () => {
            throw new Error(errorMessage);
          },
        }),
        prompt: input,
        experimental_telemetry: OpikExporter.getSettings({
          name: traceName,
        }),
      });
    } catch {
      // Expected to throw
    }

    await sdk.shutdown();

    expect(createTracesSpy).toHaveBeenCalled();
    const traceCall = createTracesSpy.mock.calls[0][0];

    expect(traceCall.traces[0]).toMatchObject({
      input: {
        prompt: input,
      },
      name: traceName,
      projectName: "opik-sdk-typescript",
    });

    expect(traceCall.traces[0].errorInfo).toBeDefined();
    const errorInfo = traceCall.traces[0].errorInfo!;
    expect(errorInfo.exceptionType).toBe("Error");
    expect(errorInfo.message).toBe(errorMessage);
  });

  it("counts each model call once when two generateText calls share a trace", async () => {
    sdk.start();

    const textModel = (
      text: string,
      inputTokens: number,
      outputTokens: number,
    ) =>
      new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: {
              total: inputTokens,
              noCache: undefined,
              cacheRead: undefined,
              cacheWrite: undefined,
            },
            outputTokens: {
              total: outputTokens,
              text: undefined,
              reasoning: undefined,
            },
          },
          content: [{ type: "text", text }],
          warnings: [],
        },
      });

    // Two AI SDK calls in one request handler: both join the handler's trace.
    await trace.getTracer("app").startActiveSpan("route", async (span) => {
      await generateText({
        model: textModel("one", 10, 20),
        prompt: "first",
        experimental_telemetry: OpikExporter.getSettings({}),
      });
      await generateText({
        model: textModel("two", 100, 200),
        prompt: "second",
        experimental_telemetry: OpikExporter.getSettings({}),
      });
      span.end();
    });

    await sdk.shutdown();

    expect(createTracesSpy).toHaveBeenCalledTimes(1);

    // Spans are upserted by id; keep the last version of each.
    const spans = [
      ...new Map(
        createSpansSpy.mock.calls
          .flatMap((call) => call[0].spans)
          .map((span) => [span.id, span]),
      ).values(),
    ];
    const llmSpans = spans.filter((span) => span.type === "llm");

    // One llm span per model call, and the trace total is 330, not 630.
    expect(llmSpans.map((span) => span.name)).toEqual([
      "ai.generateText.doGenerate",
      "ai.generateText.doGenerate",
    ]);
    const totalTokens = spans.reduce(
      (sum, span) => sum + (span.usage?.total_tokens ?? 0),
      0,
    );
    expect(totalTokens).toBe(330);

    // The second call's wrapper span is orchestration, not a model call.
    const wrapper = spans.find((span) => span.name === "ai.generateText");
    expect(wrapper).toMatchObject({ type: "general" });
    expect(wrapper!.usage).toBeUndefined();
  });

  it("counts each model call once when a tool runs a sub-agent", async () => {
    sdk.start();

    const usage = (inputTokens: number, outputTokens: number) => ({
      inputTokens: {
        total: inputTokens,
        noCache: undefined,
        cacheRead: undefined,
        cacheWrite: undefined,
      },
      outputTokens: {
        total: outputTokens,
        text: undefined,
        reasoning: undefined,
      },
    });

    // The sub-agent: a second generateText call, inside the tool.
    const research = tool({
      description: "research a topic",
      inputSchema: z.object({ topic: z.string() }),
      execute: async ({ topic }: { topic: string }) => {
        const { text } = await generateText({
          model: new MockLanguageModelV3({
            doGenerate: {
              finishReason: { unified: "stop", raw: "stop" },
              usage: usage(1000, 2000),
              content: [{ type: "text", text: `notes on ${topic}` }],
              warnings: [],
            },
          }),
          prompt: topic,
          experimental_telemetry: OpikExporter.getSettings({}),
        });
        return text;
      },
    });

    let step = 0;
    await generateText({
      model: new MockLanguageModelV3({
        doGenerate: async () =>
          step++ === 0
            ? {
                finishReason: { unified: "tool-calls", raw: "tool_calls" },
                usage: usage(30, 40),
                content: [
                  {
                    type: "tool-call",
                    toolCallId: "1",
                    toolName: "research",
                    input: JSON.stringify({ topic: "otel" }),
                  },
                ],
                warnings: [],
              }
            : {
                finishReason: { unified: "stop", raw: "stop" },
                usage: usage(5, 6),
                content: [{ type: "text", text: "done" }],
                warnings: [],
              },
      }),
      prompt: "Research otel",
      tools: { research },
      stopWhen: stepCountIs(2),
      experimental_telemetry: OpikExporter.getSettings({}),
    });

    await sdk.shutdown();

    // Spans are upserted by id; keep the last version of each.
    const spans = [
      ...new Map(
        createSpansSpy.mock.calls
          .flatMap((call) => call[0].spans)
          .map((span) => [span.id, span]),
      ).values(),
    ];
    const llmSpans = spans.filter((span) => span.type === "llm");

    // Three model calls: two steps of the agent and one of the sub-agent.
    expect(llmSpans.map((span) => span.name)).toEqual([
      "ai.generateText.doGenerate",
      "ai.generateText.doGenerate",
      "ai.generateText.doGenerate",
    ]);
    const totalTokens = spans.reduce(
      (sum, span) => sum + (span.usage?.total_tokens ?? 0),
      0,
    );
    expect(totalTokens).toBe(70 + 3000 + 11);

    // The sub-agent's wrapper span is orchestration, not a model call, and
    // stays under the tool span.
    const toolSpan = spans.find((span) => span.name === "ai.toolCall");
    expect(toolSpan).toMatchObject({ type: "tool" });
    const wrapper = spans.find((span) => span.name === "ai.generateText");
    expect(wrapper).toMatchObject({
      type: "general",
      parentSpanId: toolSpan!.id,
      input: { prompt: "otel" },
      output: { text: "notes on otel" },
    });
    expect(wrapper!.usage).toBeUndefined();

    // The sub-agent's model call is the llm span, under its wrapper.
    const subAgentCall = llmSpans.find(
      (span) => span.parentSpanId === wrapper!.id,
    );
    expect(subAgentCall).toMatchObject({
      name: "ai.generateText.doGenerate",
      model: "mock-model-id",
      provider: "mock-provider",
      input: {
        messages: [{ role: "user", content: [{ type: "text", text: "otel" }] }],
      },
      output: { text: "notes on otel" },
      usage: {
        prompt_tokens: 1000,
        completion_tokens: 2000,
        total_tokens: 3000,
      },
    });
  });

  it("generateObject", async () => {
    const input = "Describe a weather forecast";
    const objectOutput = { weather: "sunny", temperature: 72 };
    const traceName = "trace-generate-object";

    sdk.start();

    const { object } = await generateObject({
      model: new MockLanguageModelV3({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: { total: 15, noCache: undefined, cacheRead: undefined, cacheWrite: undefined },
            outputTokens: { total: 25, text: undefined, reasoning: undefined },
          },
          content: [{ type: "text", text: JSON.stringify(objectOutput) }],
          warnings: [],
        },
      }),
      schema: z.object({
        weather: z.string(),
        temperature: z.number(),
      }),
      prompt: input,
      experimental_telemetry: OpikExporter.getSettings({
        name: traceName,
      }),
    });

    await sdk.shutdown();

    expect(object).toEqual(objectOutput);
    expect(createTracesSpy).toHaveBeenCalledTimes(1);
    expect(createSpansSpy).toHaveBeenCalledTimes(1);

    const trace = createTracesSpy.mock.calls[0][0].traces[0];
    expect(trace).toMatchObject({
      input: { prompt: input },
      metadata: {},
      name: traceName,
      output: { object: objectOutput },
      projectName: "opik-sdk-typescript",
    });
    // Token usage lives only on the LLM span, never on the trace.
    expect((trace as { usage?: unknown }).usage).toBeUndefined();

    const spans = createSpansSpy.mock.calls.flatMap((call) => call[0].spans);
    expect(
      spans.some(
        (span) =>
          span.type === "llm" &&
          span.usage?.prompt_tokens === 15 &&
          span.usage?.completion_tokens === 25 &&
          span.usage?.total_tokens === 40
      )
    ).toBe(true);
  });
});
