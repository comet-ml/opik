import { describe, it, expect, vi, beforeEach } from "vitest";
import { OpikCallbackHandler } from "../src/OpikCallbackHandler";
import type { Opik, Trace, Span } from "opik";
import { AIMessage, HumanMessage } from "@langchain/core/messages";
import type { ChatGeneration } from "@langchain/core/outputs";
import { RunnableLambda } from "@langchain/core/runnables";
import { awaitAllCallbacks } from "@langchain/core/callbacks/promises";

// Mock the opik module
vi.mock("opik", () => ({
  Opik: vi.fn(),
  logger: {
    debug: vi.fn(),
    info: vi.fn(),
    warn: vi.fn(),
    error: vi.fn(),
  },
  OpikSpanType: {
    General: "general",
    Llm: "llm",
    Tool: "tool",
  },
}));

// Create mock implementations
const createMockSpan = (): Span => {
  const mockSpan = {
    span: vi.fn(),
    update: vi.fn(),
    end: vi.fn(),
  } as unknown as Span;

  // Set up the span method to return a new mock span (not itself)
  (mockSpan.span as ReturnType<typeof vi.fn>).mockReturnValue({
    span: vi.fn(),
    update: vi.fn(),
    end: vi.fn(),
  } as unknown as Span);

  return mockSpan;
};

const createMockTrace = (): Trace => {
  const mockTrace = {
    span: vi.fn(),
    update: vi.fn(),
    end: vi.fn(),
  } as unknown as Trace;

  // Set up the span method to return a new mock span
  (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(
    createMockSpan()
  );

  return mockTrace;
};

const createMockOpikClient = (): Opik =>
  ({
    trace: vi.fn(),
    flush: vi.fn().mockResolvedValue(undefined),
    config: {
      projectName: undefined,
    },
  }) as unknown as Opik;

describe("OpikCallbackHandler", () => {
  let mockOpikClient: Opik;
  let handler: OpikCallbackHandler;

  beforeEach(() => {
    vi.clearAllMocks();
    mockOpikClient = createMockOpikClient();
    (mockOpikClient.config as { projectName?: string }).projectName = undefined;
    // Set up the trace method to return a mock trace
    (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
      createMockTrace()
    );
  });

  describe("constructor", () => {
    it("should create handler with default options", () => {
      handler = new OpikCallbackHandler();

      expect(handler.name).toBe("OpikCallbackHandler");
      expect(handler).toBeInstanceOf(OpikCallbackHandler);
    });

    it("should create handler with custom client", () => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });

      expect(handler.name).toBe("OpikCallbackHandler");
    });

    it("should set project name on client config", () => {
      const projectName = "test-project";
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        projectName,
      });

      expect(mockOpikClient.config.projectName).toBe(projectName);
    });

    it("should add threadId to metadata when provided", () => {
      const threadId = "thread-123";
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        threadId,
      });

      // The threadId should be added to options.metadata
      // We can't directly test this as the options are private,
      // but we can test the behavior in handler methods
      expect(handler).toBeInstanceOf(OpikCallbackHandler);
    });

    it("should accept custom metadata and tags", () => {
      const metadata = { custom: "value" };
      const tags = ["tag1", "tag2"];

      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        metadata,
        tags: tags as [],
      });

      expect(handler).toBeInstanceOf(OpikCallbackHandler);
    });
  });

  describe("handleChainStart", () => {
    beforeEach(() => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });
    });

    it("should create a trace for root chain", async () => {
      const chain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "TestChain"],
      };

      const input = { query: "test question" };
      const runId = "run-123";

      await handler.handleChainStart(chain, input, runId);

      expect(mockOpikClient.trace).toHaveBeenCalledWith({
        name: "TestChain",
        input: { query: { value: "test question" } }, // Input gets processed
        tags: undefined,
        metadata: {},
        threadId: undefined,
      });
    });

    it("should create a span for child chain", async () => {
      const mockTrace = createMockTrace();
      const mockParentSpan = createMockSpan();
      const mockChildSpan = createMockSpan();

      // Parent span should return child span when .span() is called
      (mockParentSpan.span as ReturnType<typeof vi.fn>).mockReturnValue(
        mockChildSpan
      );

      // Trace should return parent span when .span() is called
      (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(
        mockParentSpan
      );

      // First create a parent trace
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );

      const parentChain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "ParentChain"],
      };

      const childChain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "ChildChain"],
      };

      const parentRunId = "parent-123";
      const childRunId = "child-456";
      const input = { query: "test" };

      // Start parent chain
      await handler.handleChainStart(parentChain, input, parentRunId);

      // Start child chain
      await handler.handleChainStart(
        childChain,
        input,
        childRunId,
        parentRunId
      );

      // Should call span() on the parent span (not the trace)
      expect(mockParentSpan.span).toHaveBeenCalledWith({
        type: "general", // Default type from OpikSpanType.General
        name: "ChildChain",
        input: { query: { value: "test" } }, // Input gets processed
        tags: undefined,
        metadata: {},
        model: undefined,
        provider: undefined,
      });
    });

    it("should skip chains with langsmith:hidden tag", async () => {
      const chain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "HiddenChain"],
      };

      const input = { query: "test" };
      const runId = "run-123";
      const tags = ["langsmith:hidden"];

      await handler.handleChainStart(chain, input, runId, undefined, tags);

      expect(mockOpikClient.trace).not.toHaveBeenCalled();
    });
  });

  describe("handler metadata and threadId on root runs", () => {
    const serialized = (kind: string, name: string) => ({
      lc: 1 as const,
      type: "not_implemented" as const,
      id: ["langchain", kind, name],
    });

    type RootStarter = (
      handler: OpikCallbackHandler,
      runMetadata?: Record<string, unknown>
    ) => Promise<void>;

    const starters: Array<[string, RootStarter]> = [
      [
        "handleChatModelStart",
        (h, m) =>
          h.handleChatModelStart(
            serialized("chat_models", "ChatTest"),
            [[new HumanMessage("hi")]],
            "run-1",
            undefined,
            undefined,
            undefined,
            m
          ),
      ],
      [
        "handleLLMStart",
        (h, m) =>
          h.handleLLMStart(
            serialized("llms", "LlmTest"),
            ["hi"],
            "run-1",
            undefined,
            undefined,
            undefined,
            m
          ),
      ],
      [
        "handleToolStart",
        (h, m) =>
          h.handleToolStart(
            serialized("tools", "ToolTest"),
            "{}",
            "run-1",
            undefined,
            undefined,
            m
          ),
      ],
      [
        "handleRetrieverStart",
        (h, m) =>
          h.handleRetrieverStart(
            serialized("retrievers", "RetrieverTest"),
            "query",
            "run-1",
            undefined,
            undefined,
            m
          ),
      ],
      [
        "handleChainStart",
        (h, m) =>
          h.handleChainStart(
            serialized("chains", "ChainTest"),
            { query: "q" },
            "run-1",
            undefined,
            undefined,
            m
          ),
      ],
    ];

    const traceArgs = () =>
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mock.calls[0][0];

    it.each(starters)(
      "%s merges the handler metadata into the root trace",
      async (_name, start) => {
        handler = new OpikCallbackHandler({
          client: mockOpikClient,
          metadata: { env: "prod" },
        });

        await start(handler);

        expect(traceArgs().metadata).toEqual(
          expect.objectContaining({ env: "prod" })
        );
        expect(traceArgs().threadId).toBeUndefined();
      }
    );

    it.each(starters)(
      "%s keeps the run metadata next to the handler metadata",
      async (_name, start) => {
        handler = new OpikCallbackHandler({
          client: mockOpikClient,
          metadata: { env: "prod" },
        });

        await start(handler, { run_key: "run" });

        expect(traceArgs().metadata).toEqual(
          expect.objectContaining({ env: "prod", run_key: "run" })
        );
      }
    );

    it.each(starters)(
      "%s lets the run metadata win over the handler metadata for the same key",
      async (_name, start) => {
        handler = new OpikCallbackHandler({
          client: mockOpikClient,
          metadata: { env: "prod", only_handler: "h" },
        });

        await start(handler, { env: "staging" });

        expect(traceArgs().metadata).toEqual(
          expect.objectContaining({ env: "staging", only_handler: "h" })
        );
      }
    );

    it.each(starters)(
      "%s applies the threadId option to the root trace",
      async (_name, start) => {
        handler = new OpikCallbackHandler({
          client: mockOpikClient,
          threadId: "thread-123",
        });

        await start(handler);

        expect(traceArgs().threadId).toBe("thread-123");
        expect(traceArgs().metadata).toEqual(
          expect.objectContaining({ threadId: "thread-123" })
        );
      }
    );

    it("applies the handler metadata to the root span as well", async () => {
      const mockTrace = createMockTrace();
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        metadata: { env: "prod" },
      });

      await starters[0][1](handler, { run_key: "run" });

      const spanArgs = (mockTrace.span as ReturnType<typeof vi.fn>).mock
        .calls[0][0];
      expect(spanArgs.metadata).toEqual(
        expect.objectContaining({ env: "prod", run_key: "run" })
      );
    });

    it("does not add the handler metadata to a child span", async () => {
      const mockTrace = createMockTrace();
      const mockRootSpan = createMockSpan();
      (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(
        mockRootSpan
      );
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        metadata: { env: "prod" },
      });

      await handler.handleChainStart(
        serialized("chains", "Parent"),
        { query: "q" },
        "parent-1"
      );
      await handler.handleToolStart(
        serialized("tools", "ToolTest"),
        "{}",
        "child-1",
        "parent-1"
      );

      const childArgs = (mockRootSpan.span as ReturnType<typeof vi.fn>).mock
        .calls[0][0];
      expect(childArgs.metadata).not.toHaveProperty("env");
    });
  });

  describe("handleChainEnd", () => {
    beforeEach(() => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });
    });

    it("should update and end span", async () => {
      const mockTrace = createMockTrace();
      const mockSpan = createMockSpan();
      (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(mockSpan);
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );

      // First start a chain to create the trace
      const chain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "TestChain"],
      };

      const runId = "run-123";
      await handler.handleChainStart(chain, { query: "test" }, runId);

      // Now end the chain
      const output = { answer: "response" };
      await handler.handleChainEnd(output, runId);

      // The span's update method should be called (not the trace's update)
      expect(mockSpan.update).toHaveBeenCalledWith({
        output: expect.any(Object),
        errorInfo: undefined,
        tags: undefined,
        usage: undefined,
        metadata: undefined,
        endTime: expect.any(Date),
      });
    });
  });

  describe("handleChainError", () => {
    beforeEach(() => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });
    });

    it("should handle chain errors", async () => {
      const mockTrace = createMockTrace();
      const mockSpan = createMockSpan();
      (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(mockSpan);
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );

      // Start a chain
      const chain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "TestChain"],
      };

      const runId = "run-123";
      await handler.handleChainStart(chain, { query: "test" }, runId);

      // Simulate an error
      const error = new Error("Test error");
      await handler.handleChainError(error, runId);

      // The span's update method should be called (not the trace's update)
      expect(mockSpan.update).toHaveBeenCalledWith({
        output: undefined,
        errorInfo: {
          message: "Test error",
          exceptionType: "Error",
          traceback: expect.any(String),
        },
        tags: undefined,
        usage: undefined,
        metadata: undefined,
        endTime: expect.any(Date),
      });
    });
  });

  describe("handleLLMEnd", () => {
    const llm = {
      lc: 1 as const,
      type: "not_implemented" as const,
      id: ["langchain", "chat_models", "anthropic", "ChatAnthropic"],
    };

    beforeEach(() => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });
    });

    it("should log usage of a chat model that only reports usage_metadata", async () => {
      const mockTrace = createMockTrace();
      const mockSpan = createMockSpan();
      (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(mockSpan);
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );

      const runId = "run-llm";
      await handler.handleChatModelStart(
        llm,
        [[new HumanMessage("Hi")]],
        runId
      );

      // What ChatAnthropic.invoke() returns: the raw API usage in llmOutput,
      // no tokenUsage, and the call's usage on the message.
      const generations: ChatGeneration[][] = [
        [
          {
            text: "Hello",
            message: new AIMessage({
              content: "Hello",
              usage_metadata: {
                input_tokens: 12,
                output_tokens: 5,
                total_tokens: 17,
              },
            }),
          },
        ],
      ];
      await handler.handleLLMEnd(
        {
          generations,
          llmOutput: {
            id: "msg_1",
            model: "claude-sonnet-4-5",
            stop_reason: "end_turn",
            usage: { input_tokens: 12, output_tokens: 5 },
          },
        },
        runId
      );

      expect(mockSpan.update).toHaveBeenCalledWith(
        expect.objectContaining({
          usage: { prompt_tokens: 12, completion_tokens: 5, total_tokens: 17 },
        })
      );
    });
  });

  describe("concurrent root runs", () => {
    const chain = {
      lc: 1 as const,
      type: "not_implemented" as const,
      id: ["langchain", "chains", "TestChain"],
    };

    const createdTraces = () =>
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mock.results.map(
        (result) => result.value as Trace
      );

    beforeEach(() => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockImplementation(
        () => createMockTrace()
      );
    });

    it("should end each root run's trace when they overlap", async () => {
      await handler.handleChainStart(chain, { query: "a" }, "run-a");
      await handler.handleChainStart(chain, { query: "b" }, "run-b");
      await handler.handleChainEnd({ answer: "a" }, "run-a");
      await handler.handleChainEnd({ answer: "b" }, "run-b");

      const [traceA, traceB] = createdTraces();
      expect(traceA.update).toHaveBeenCalledWith({
        output: { answer: { value: "a" } },
        errorInfo: undefined,
        endTime: expect.any(Date),
      });
      expect(traceB.update).toHaveBeenCalledWith({
        output: { answer: { value: "b" } },
        errorInfo: undefined,
        endTime: expect.any(Date),
      });
    });

    it("should keep the runs of a batch in separate, ended traces", async () => {
      const inner = RunnableLambda.from(
        async ({ id, delay }: { id: string; delay: number }) => {
          await new Promise((resolve) => setTimeout(resolve, delay));
          return `inner ${id}`;
        }
      );
      const outer = RunnableLambda.from(
        async (input: { id: string; delay: number }, config) =>
          `outer ${await inner.invoke(input, config)}`
      );

      await outer.batch(
        [
          { id: "a", delay: 20 },
          { id: "b", delay: 1 },
        ],
        { callbacks: [handler] }
      );
      await awaitAllCallbacks();

      const traces = createdTraces();
      expect(traces).toHaveLength(2);

      const traceOutputs = traces.map(
        (trace) =>
          (trace.update as ReturnType<typeof vi.fn>).mock.calls[0]?.[0]?.output
      );
      expect(traceOutputs).toEqual(
        expect.arrayContaining([
          { output: { value: "outer inner a" } },
          { output: { value: "outer inner b" } },
        ])
      );

      for (const trace of traces) {
        expect(trace.update).toHaveBeenCalledWith(
          expect.objectContaining({ endTime: expect.any(Date) })
        );
        const outerSpan = (trace.span as ReturnType<typeof vi.fn>).mock
          .results[0].value as Span;
        const innerSpan = (outerSpan.span as ReturnType<typeof vi.fn>).mock
          .results[0].value as Span;
        expect(outerSpan.update).toHaveBeenCalledWith(
          expect.objectContaining({ endTime: expect.any(Date) })
        );
        expect(innerSpan.update).toHaveBeenCalledWith(
          expect.objectContaining({ endTime: expect.any(Date) })
        );
      }
    });

    it("should drop a root run that never ends once it is idle past the TTL", async () => {
      vi.useFakeTimers({ toFake: ["Date"] });
      try {
        vi.setSystemTime(new Date(0));
        handler = new OpikCallbackHandler({
          client: mockOpikClient,
          traceTtlMs: 1000,
        });

        // Stopping a stream early means LangChain never sends its end callback.
        const stream = await RunnableLambda.from(async function* () {
          yield "a";
          yield "b";
        }).stream("x", { callbacks: [handler] });
        for await (const chunk of stream) {
          expect(chunk).toBe("a");
          break;
        }
        await awaitAllCallbacks();

        vi.setSystemTime(new Date(2000));
        await handler.handleChainStart(chain, { query: "b" }, "run-b");
        await handler.handleChainEnd({ answer: "b" }, "run-b");

        const state = handler as unknown as {
          tracerMap: Map<string, unknown>;
          rootTraces: Map<string, unknown>;
        };
        expect(state.tracerMap.size).toBe(0);
        expect(state.rootTraces.size).toBe(0);
      } finally {
        vi.useRealTimers();
      }
    });

    it("should keep a root run that had activity within the TTL", async () => {
      vi.useFakeTimers({ toFake: ["Date"] });
      try {
        vi.setSystemTime(new Date(0));
        handler = new OpikCallbackHandler({
          client: mockOpikClient,
          traceTtlMs: 1000,
        });

        await handler.handleChainStart(chain, { query: "a" }, "run-a");
        vi.setSystemTime(new Date(800));
        await handler.handleChainStart(chain, { step: 1 }, "step-a", "run-a");
        vi.setSystemTime(new Date(1600));
        await handler.handleChainStart(chain, { query: "b" }, "run-b");
        await handler.handleChainEnd({ step: 1 }, "step-a");
        await handler.handleChainEnd({ answer: "a" }, "run-a");

        const [traceA] = createdTraces();
        expect(traceA.update).toHaveBeenCalledWith(
          expect.objectContaining({ output: { answer: { value: "a" } } })
        );
      } finally {
        vi.useRealTimers();
      }
    });
  });

  describe("flushAsync", () => {
    beforeEach(() => {
      handler = new OpikCallbackHandler({ client: mockOpikClient });
    });

    it("should call client flush", async () => {
      await handler.flushAsync();

      expect(mockOpikClient.flush).toHaveBeenCalled();
    });
  });
});
