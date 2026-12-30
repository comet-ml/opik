import { OpenTelemetry } from "@ai-sdk/otel";
import { NodeSDK } from "@opentelemetry/sdk-node";
import { generateText, registerTelemetry } from "ai";
import { MockLanguageModelV4 } from "ai/test";
import { Opik } from "opik";
import { OpikExporter } from "../src/exporter";
import { mockAPIFunction } from "./mockUtils";

describe("Opik - Vercel AI SDK 7", () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  // Keep in sync with "Trace Name and Thread ID on AI SDK 7" in README.md.
  it("sets the trace name and thread ID from runtimeContext", async () => {
    const client = new Opik({ projectName: "test-project" });
    const createTraces = vi
      .spyOn(client.api.traces, "createTraces")
      .mockImplementation(mockAPIFunction as never);
    vi.spyOn(client.api.spans, "createSpans").mockImplementation(
      mockAPIFunction as never
    );

    const sdk = new NodeSDK({ traceExporter: new OpikExporter({ client }) });
    sdk.start();
    registerTelemetry(
      new OpenTelemetry({
        enrichSpan: ({ runtimeContext }) => ({
          "ai.telemetry.metadata.traceName": runtimeContext?.traceName as string,
          "ai.telemetry.metadata.threadId": runtimeContext?.threadId as string,
        }),
      })
    );

    await generateText({
      model: new MockLanguageModelV4({
        doGenerate: {
          finishReason: { unified: "stop", raw: "stop" },
          usage: {
            inputTokens: {
              total: 10,
              noCache: undefined,
              cacheRead: undefined,
              cacheWrite: undefined,
            },
            outputTokens: { total: 20, text: undefined, reasoning: undefined },
          },
          content: [{ type: "text", text: "Hello, world!" }],
          warnings: [],
        },
      }),
      prompt: "Hello, test!",
      runtimeContext: {
        traceName: "custom-trace-name",
        threadId: "conversation-456",
      },
      telemetry: {
        includeRuntimeContext: { traceName: true, threadId: true },
      },
    });
    await sdk.shutdown();

    const traces = createTraces.mock.calls.flatMap(([{ traces }]) => traces);
    expect(traces.at(-1)).toMatchObject({
      name: "custom-trace-name",
      threadId: "conversation-456",
    });
  });
});
