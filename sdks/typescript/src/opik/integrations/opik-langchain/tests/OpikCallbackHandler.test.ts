import { describe, it, expect, vi, beforeEach } from "vitest";
import { OpikCallbackHandler } from "../src/OpikCallbackHandler";
import type { Opik, Trace, Span } from "opik";
import { AIMessage, HumanMessage } from "@langchain/core/messages";
import type { ChatGeneration } from "@langchain/core/outputs";
import { RunnableLambda } from "@langchain/core/runnables";
import { CallbackManager } from "@langchain/core/callbacks/manager";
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

    it("should log to the given project without changing the client's project", async () => {
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        projectName: "test-project",
      });

      await handler.handleChainStart(
        {
          lc: 1 as const,
          type: "not_implemented" as const,
          id: ["langchain", "chains", "TestChain"],
        },
        { query: "q" },
        "run-project"
      );

      expect(mockOpikClient.trace).toHaveBeenCalledWith(
        expect.objectContaining({ projectName: "test-project" })
      );
      expect(mockOpikClient.config.projectName).toBeUndefined();
    });

    it("should keep each handler's project when handlers share a client", async () => {
      const chain = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chains", "TestChain"],
      };
      const first = new OpikCallbackHandler({
        client: mockOpikClient,
        projectName: "project-a",
      });
      const second = new OpikCallbackHandler({
        client: mockOpikClient,
        projectName: "project-b",
      });

      await first.handleChainStart(chain, { query: "q" }, "run-a");
      await second.handleChainStart(chain, { query: "q" }, "run-b");

      const traceCalls = (mockOpikClient.trace as ReturnType<typeof vi.fn>).mock
        .calls;
      expect(traceCalls[0][0]).toMatchObject({ projectName: "project-a" });
      expect(traceCalls[1][0]).toMatchObject({ projectName: "project-b" });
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
        tags,
      });

      expect(handler).toBeInstanceOf(OpikCallbackHandler);
    });

    it("should pass configured tags to the root trace", async () => {
      const tags = ["tag1", "tag2"];
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        tags,
      });

      await handler.handleChainStart(
        {
          lc: 1 as const,
          type: "not_implemented" as const,
          id: ["langchain", "chains", "TestChain"],
        },
        { query: "q" },
        "run-tags"
      );

      expect(mockOpikClient.trace).toHaveBeenCalledWith(
        expect.objectContaining({ tags: ["tag1", "tag2"] })
      );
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

  describe("handleChatModelStart", () => {
    it("should merge handler metadata into the root chat model trace", async () => {
      handler = new OpikCallbackHandler({
        client: mockOpikClient,
        metadata: { environment: "test", shared: "handler" },
        threadId: "thread-123",
      });
      const llm = {
        lc: 1 as const,
        type: "not_implemented" as const,
        id: ["langchain", "chat_models", "TestChatModel"],
      };

      await handler.handleChatModelStart(
        llm,
        [[new HumanMessage("Hi")]],
        "root-chat-model",
        undefined,
        undefined,
        undefined,
        { shared: "run", runOnly: true }
      );

      expect(mockOpikClient.trace).toHaveBeenCalledWith(
        expect.objectContaining({
          threadId: "thread-123",
          metadata: expect.objectContaining({
            environment: "test",
            shared: "handler",
            runOnly: true,
            threadId: "thread-123",
          }),
        })
      );
    });

    it.each([
      ["google_genai", "google_ai"],
      ["amazon_bedrock", "bedrock"],
    ])(
      "should log LangChain's %s provider under Opik's %s",
      async (lsProvider, provider) => {
        handler = new OpikCallbackHandler({ client: mockOpikClient });
        const mockTrace = createMockTrace();
        (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
          mockTrace
        );

        await handler.handleChatModelStart(
          {
            lc: 1 as const,
            type: "not_implemented" as const,
            id: ["langchain", "chat_models", "TestChatModel"],
          },
          [[new HumanMessage("Hi")]],
          "chat-run",
          undefined,
          undefined,
          undefined,
          { ls_provider: lsProvider, ls_model_name: "test-model" }
        );

        expect(mockTrace.span).toHaveBeenCalledWith(
          expect.objectContaining({ provider, model: "test-model" })
        );
      }
    );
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

    it("should log the cache of a ChatAnthropic call on the span", async () => {
      const mockTrace = createMockTrace();
      const mockSpan = createMockSpan();
      (mockTrace.span as ReturnType<typeof vi.fn>).mockReturnValue(mockSpan);
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(
        mockTrace
      );

      const runId = "run-cache";
      await handler.handleChatModelStart(
        llm,
        [[new HumanMessage("Hi")]],
        runId
      );

      // Anthropic's own usage has the new input only; the message count has it
      // all.
      const generations: ChatGeneration[][] = [
        [
          {
            text: "Hello",
            message: new AIMessage({
              content: "Hello",
              usage_metadata: {
                input_tokens: 3050,
                output_tokens: 5,
                total_tokens: 3055,
                input_token_details: { cache_read: 3000, cache_creation: 0 },
              },
              response_metadata: {
                usage: {
                  input_tokens: 50,
                  cache_read_input_tokens: 3000,
                  cache_creation_input_tokens: 0,
                },
              },
            }),
          },
        ],
      ];
      await handler.handleLLMEnd({ generations }, runId);

      expect(mockSpan.update).toHaveBeenCalledWith(
        expect.objectContaining({
          usage: {
            prompt_tokens: 3050,
            completion_tokens: 5,
            total_tokens: 3055,
            "original_usage.prompt_tokens": 3050,
            "original_usage.completion_tokens": 5,
            "original_usage.total_tokens": 3055,
            "original_usage.prompt_tokens_details.cached_tokens": 3000,
            "original_usage.cache_read_input_tokens": 3000,
            "original_usage.cache_creation_input_tokens": 0,
          },
        })
      );
    });
  });

  // LangChain reports an agent's actions and its end on the run of the agent
  // chain, so these go through its callback manager to use the same run ids.
  describe("agent runs", () => {
    const serialized = (name: string) => ({
      lc: 1 as const,
      type: "not_implemented" as const,
      id: ["langchain", "agents", name],
    });
    const question = { input: "What is the weather in Paris?" };
    const answer = { output: "It is sunny in Paris." };

    const runAgent = async (manager: CallbackManager) => {
      const agent = await manager.handleChainStart(
        serialized("AgentExecutor"),
        question
      );
      await agent.handleAgentAction({
        tool: "search",
        toolInput: "weather in Paris",
        log: "Thought: look it up",
      });
      await agent.handleAgentEnd({
        returnValues: answer,
        log: "Final Answer: It is sunny in Paris.",
      });
      await agent.handleChainEnd(answer);
    };

    let trace: Trace;
    let manager: CallbackManager;

    beforeEach(() => {
      trace = createMockTrace();
      (mockOpikClient.trace as ReturnType<typeof vi.fn>).mockReturnValue(trace);
      handler = new OpikCallbackHandler({ client: mockOpikClient });
      manager = new CallbackManager();
      manager.addHandler(handler, true);
    });

    it("should log the output of the agent chain on its trace", async () => {
      await runAgent(manager);
      await awaitAllCallbacks();

      expect(trace.update).toHaveBeenCalledTimes(1);
      expect(trace.update).toHaveBeenCalledWith(
        expect.objectContaining({
          output: { output: { value: "It is sunny in Paris." } },
        })
      );
    });

    it("should keep the input of an agent that runs inside a chain", async () => {
      const outer = await manager.handleChainStart(
        serialized("Outer"),
        question
      );
      await runAgent(outer.getChild());
      await outer.handleChainEnd(answer);
      await awaitAllCallbacks();

      const outerSpan = (trace.span as ReturnType<typeof vi.fn>).mock.results[0]
        .value as Span;
      expect(outerSpan.span).toHaveBeenCalledTimes(1);
      expect(outerSpan.span).toHaveBeenCalledWith(
        expect.objectContaining({
          name: "AgentExecutor",
          input: { input: { value: "What is the weather in Paris?" } },
        })
      );
      const agentSpan = (outerSpan.span as ReturnType<typeof vi.fn>).mock
        .results[0].value as Span;
      const updates = (agentSpan.update as ReturnType<typeof vi.fn>).mock.calls;
      expect(updates.map(([update]) => update.input)).toEqual([undefined]);
      expect(updates[0][0].output).toEqual({
        output: { value: "It is sunny in Paris." },
      });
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
