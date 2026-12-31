import type OpenAI from "openai";
import {
  buildStreamOutput,
  getToolCallOutput,
  parseChunk,
  parseCompletionOutput,
  parseInputArgs,
  parseUsage,
} from "../src/parsers";

type ToolCallDelta =
  OpenAI.Chat.Completions.ChatCompletionChunk.Choice.Delta.ToolCall;

const toolCallChunk = (
  toolCalls: ToolCallDelta[]
): OpenAI.Chat.Completions.ChatCompletionChunk => ({
  id: "chatcmpl-1",
  object: "chat.completion.chunk",
  created: 0,
  model: "gpt-5.5",
  choices: [
    {
      index: 0,
      delta: { tool_calls: toolCalls },
      finish_reason: null,
      logprobs: null,
    },
  ],
});

const collectToolCalls = (
  chunks: OpenAI.Chat.Completions.ChatCompletionChunk[]
): ToolCallDelta[] =>
  chunks.flatMap((chunk) => {
    const parsed = parseChunk(chunk);
    return parsed.isToolCall ? parsed.data : [];
  });

describe("OpenAI Parsers", () => {
  describe("parseInputArgs", () => {
    describe("chat completion requests", () => {
      it("should log the token limit, reasoning and tier parameters", () => {
        const parameters = {
          max_completion_tokens: 100,
          reasoning_effort: "low",
          verbosity: "low",
          service_tier: "flex",
          parallel_tool_calls: false,
        };

        const result = parseInputArgs({
          model: "gpt-5.5",
          messages: [{ role: "user", content: "hi" }],
          ...parameters,
        });

        expect(result.modelParameters).toEqual(parameters);
      });
    });

    describe("decisions requests", () => {
      const questions = [
        {
          name: "is_complaint",
          type: "predicate",
          instructions: "Is the customer complaining?",
        },
      ];

      it("should log input and questions", () => {
        const result = parseInputArgs({
          model: "gpt-6-luna",
          input: "I was charged twice!",
          questions,
        });

        expect(result.model).toBe("gpt-6-luna");
        expect(result.input).toEqual({
          input: "I was charged twice!",
          questions,
        });
      });
    });
  });

  describe("parseCompletionOutput", () => {
    describe("embedding responses", () => {
      it("should parse single embedding response", () => {
        const embeddingResponse = {
          data: [
            {
              embedding: [0.0023, -0.0093, 0.0045, 0.0012, -0.0078, 0.0034],
              index: 0,
              object: "embedding",
            },
          ],
          model: "text-embedding-3-small",
          object: "list",
          usage: { prompt_tokens: 8, total_tokens: 8 },
        };

        const result = parseCompletionOutput(embeddingResponse);

        expect(result).toBeDefined();
        expect(result).toHaveProperty("embeddings");
        expect(
          Array.isArray((result as { embeddings: unknown[] }).embeddings)
        ).toBe(true);
        expect(
          (result as { embeddings: { index: number; dimensions: number }[] })
            .embeddings[0]
        ).toEqual({
          embedding: [0.0023, -0.0093, 0.0045, 0.0012, -0.0078, "..."],
          index: 0,
          dimensions: 6,
        });
      });

      it("should parse batch embedding response with multiple embeddings", () => {
        const batchEmbeddingResponse = {
          data: [
            {
              embedding: [0.001, 0.002, 0.003],
              index: 0,
              object: "embedding",
            },
            {
              embedding: [0.004, 0.005, 0.006],
              index: 1,
              object: "embedding",
            },
          ],
          model: "text-embedding-3-small",
          object: "list",
        };

        const result = parseCompletionOutput(batchEmbeddingResponse);

        expect(result).toBeDefined();
        expect((result as { embeddings: unknown[] }).embeddings).toHaveLength(
          2
        );
        expect(
          (result as { embeddings: { index: number }[] }).embeddings[0].index
        ).toBe(0);
        expect(
          (result as { embeddings: { index: number }[] }).embeddings[1].index
        ).toBe(1);
      });

      it("should truncate large embedding vectors", () => {
        const largeEmbedding = Array.from(
          { length: 1536 },
          (_, i) => i * 0.001
        );
        const embeddingResponse = {
          data: [
            {
              embedding: largeEmbedding,
              index: 0,
            },
          ],
        };

        const result = parseCompletionOutput(embeddingResponse);

        expect(result).toBeDefined();
        const embeddings = (
          result as {
            embeddings: { embedding: unknown[]; dimensions: number }[];
          }
        ).embeddings;
        expect(embeddings[0].embedding).toHaveLength(6); // 5 values + "..."
        expect(embeddings[0].embedding[5]).toBe("...");
        expect(embeddings[0].dimensions).toBe(1536);
      });

      it("should not truncate small embedding vectors", () => {
        const smallEmbedding = [0.1, 0.2, 0.3];
        const embeddingResponse = {
          data: [
            {
              embedding: smallEmbedding,
              index: 0,
            },
          ],
        };

        const result = parseCompletionOutput(embeddingResponse);

        expect(result).toBeDefined();
        const embeddings = (
          result as {
            embeddings: { embedding: number[]; dimensions: number }[];
          }
        ).embeddings;
        expect(embeddings[0].embedding).toEqual([0.1, 0.2, 0.3]);
        expect(embeddings[0].dimensions).toBe(3);
      });
    });

    describe("chat completion responses (existing behavior)", () => {
      it("should parse choices format", () => {
        const chatResponse = {
          choices: [
            {
              message: {
                role: "assistant",
                content: "Hello, how can I help you?",
              },
            },
          ],
        };

        const result = parseCompletionOutput(chatResponse);

        expect(result).toBeDefined();
        expect(result).toHaveProperty("role", "assistant");
        expect(result).toHaveProperty("content", "Hello, how can I help you?");
      });

      it("should parse output_text format", () => {
        const responseApiResponse = {
          output_text: "This is the response text",
        };

        const result = parseCompletionOutput(responseApiResponse);

        expect(result).toBeDefined();
        expect(result).toEqual({ content: "This is the response text" });
      });
    });

    describe("decisions responses", () => {
      it("should parse answers format", () => {
        const answers = [
          { name: "is_complaint", type: "predicate", probability: 0.98 },
          { name: "topic", type: "refusal" },
        ];
        const decision = {
          answers,
          model: "gpt-6-luna",
          usage: { input_tokens: 120, output_tokens: 0, total_tokens: 120 },
        };

        const result = parseCompletionOutput(decision);

        expect(result).toEqual({ answers });
      });
    });

    describe("edge cases", () => {
      it("should return undefined for unrecognized formats", () => {
        const unknownResponse = { foo: "bar" };
        const result = parseCompletionOutput(unknownResponse);
        expect(result).toBeUndefined();
      });

      it("should return undefined for empty data array", () => {
        const emptyDataResponse = { data: [] };
        const result = parseCompletionOutput(emptyDataResponse);
        expect(result).toBeUndefined();
      });

      it("should return undefined for data array without embedding field", () => {
        const noEmbeddingResponse = {
          data: [{ index: 0, text: "not an embedding" }],
        };
        const result = parseCompletionOutput(noEmbeddingResponse);
        expect(result).toBeUndefined();
      });
    });
  });

  describe("parseUsage", () => {
    describe("embedding usage (no completion_tokens)", () => {
      it("should parse embedding usage with prompt_tokens and total_tokens only", () => {
        const embeddingResponse = {
          usage: {
            prompt_tokens: 8,
            total_tokens: 8,
          },
        };

        const result = parseUsage(embeddingResponse);

        expect(result).toBeDefined();
        expect(result?.prompt_tokens).toBe(8);
        expect(result?.total_tokens).toBe(8);
        expect(result?.completion_tokens).toBe(0);
      });

      it("should include original_usage fields", () => {
        const embeddingResponse = {
          usage: {
            prompt_tokens: 10,
            total_tokens: 10,
          },
        };

        const result = parseUsage(embeddingResponse);

        expect(result).toBeDefined();
        expect(result?.["original_usage.prompt_tokens"]).toBe(10);
        expect(result?.["original_usage.total_tokens"]).toBe(10);
      });
    });

    describe("completion usage (existing behavior)", () => {
      it("should parse standard completion usage with all three token fields", () => {
        const completionResponse = {
          usage: {
            prompt_tokens: 10,
            completion_tokens: 20,
            total_tokens: 30,
          },
        };

        const result = parseUsage(completionResponse);

        expect(result).toBeDefined();
        expect(result?.prompt_tokens).toBe(10);
        expect(result?.completion_tokens).toBe(20);
        expect(result?.total_tokens).toBe(30);
      });

      it("should parse response API usage format", () => {
        const responseApiUsage = {
          usage: {
            input_tokens: 15,
            output_tokens: 25,
            total_tokens: 40,
          },
        };

        const result = parseUsage(responseApiUsage);

        expect(result).toBeDefined();
        expect(result?.prompt_tokens).toBe(15);
        expect(result?.completion_tokens).toBe(25);
        expect(result?.total_tokens).toBe(40);
      });
    });

    describe("edge cases", () => {
      it("should return undefined for missing usage", () => {
        const noUsageResponse = { model: "gpt-4" };
        const result = parseUsage(noUsageResponse);
        expect(result).toBeUndefined();
      });

      it("should return undefined for null usage", () => {
        const nullUsageResponse = { usage: null };
        const result = parseUsage(nullUsageResponse);
        expect(result).toBeUndefined();
      });

      it("should return undefined for empty object", () => {
        const result = parseUsage({});
        expect(result).toBeUndefined();
      });

      it("should filter out non-numeric fields from OpenRouter responses", () => {
        const openRouterResponse = {
          usage: {
            prompt_tokens: 100,
            completion_tokens: 50,
            total_tokens: 150,
            is_byok: false,
            cost_details: {
              upstream_inference_cost: null,
            },
          },
        };

        const result = parseUsage(openRouterResponse);

        expect(result).toBeDefined();
        expect(result?.prompt_tokens).toBe(100);
        expect(result?.completion_tokens).toBe(50);
        expect(result?.total_tokens).toBe(150);
        expect(result?.["original_usage.prompt_tokens"]).toBe(100);
        expect(result?.["original_usage.completion_tokens"]).toBe(50);
        expect(result?.["original_usage.total_tokens"]).toBe(150);
        // Non-numeric fields should be filtered out
        expect(result?.["original_usage.is_byok"]).toBeUndefined();
        expect(result?.["original_usage.cost_details.upstream_inference_cost"]).toBeUndefined();
      });

      it("should include numeric fields from nested objects", () => {
        const responseWithNestedNumericFields = {
          usage: {
            prompt_tokens: 10,
            completion_tokens: 20,
            total_tokens: 30,
            completion_tokens_details: {
              reasoning_tokens: 5,
              accepted_prediction_tokens: 3,
            },
          },
        };

        const result = parseUsage(responseWithNestedNumericFields);

        expect(result).toBeDefined();
        expect(result?.prompt_tokens).toBe(10);
        expect(result?.completion_tokens).toBe(20);
        expect(result?.total_tokens).toBe(30);
        expect(result?.["original_usage.completion_tokens_details.reasoning_tokens"]).toBe(5);
        expect(result?.["original_usage.completion_tokens_details.accepted_prediction_tokens"]).toBe(3);
      });
    });

    describe("response API web searches", () => {
      const webSearchCall = (action: Record<string, unknown>) => ({
        type: "web_search_call",
        status: "completed",
        action,
      });
      const search = webSearchCall({ type: "search", query: "weather" });
      const openPage = webSearchCall({
        type: "open_page",
        url: "https://example.com",
      });
      const findInPage = webSearchCall({
        type: "find_in_page",
        url: "https://example.com",
        pattern: "Paris",
      });
      const functionCall = { type: "function_call", name: "get_weather" };
      const message = { type: "message", role: "assistant", content: [] };
      const usage = { input_tokens: 15, output_tokens: 25, total_tokens: 40 };

      it.each([
        ["counts search actions", [search, search, message], undefined, 2],
        [
          "skips open_page and find_in_page actions",
          [search, openPage, findInPage, message],
          undefined,
          1,
        ],
        [
          "logs no count for open_page and find_in_page only",
          [openPage, findInPage, message],
          undefined,
          undefined,
        ],
        [
          "skips other tool calls",
          [functionCall, search, message],
          undefined,
          1,
        ],
        ["logs no count without searches", [message], undefined, undefined],
        [
          "prefers tool_usage over the output items",
          [search, search, message],
          { web_search: { num_requests: 1 } },
          1,
        ],
        [
          "logs no count when tool_usage reports none",
          [search, message],
          { web_search: { num_requests: 0 } },
          undefined,
        ],
      ])("%s", (_, output, toolUsage, expected) => {
        const result = parseUsage({ usage, output, tool_usage: toolUsage });

        expect(result?.prompt_tokens).toBe(15);
        expect(result?.["original_usage.web_search_requests"]).toBe(expected);
      });
    });
  });

  describe("streamed tool calls", () => {
    const callFor = (index: number) => ({
      index,
      id: `call_${crypto.randomUUID()}`,
      type: "function" as const,
      function: {
        name: `fn_${crypto.randomUUID()}`,
        arguments: JSON.stringify({ value: crypto.randomUUID() }),
      },
    });

    const expectedCall = (call: ReturnType<typeof callFor>) => ({
      id: call.id,
      type: call.type,
      function: { ...call.function },
    });

    it("keeps parallel tool calls apart, matching fragments by index", () => {
      const first = callFor(0);
      const second = callFor(1);
      const cut = (args: string) => Math.floor(args.length / 2);
      const firstArgs = first.function.arguments;
      const secondArgs = second.function.arguments;

      const fragments = collectToolCalls([
        toolCallChunk([
          { ...first, function: { name: first.function.name, arguments: "" } },
        ]),
        toolCallChunk([
          {
            index: 0,
            function: { arguments: firstArgs.slice(0, cut(firstArgs)) },
          },
        ]),
        toolCallChunk([
          {
            ...second,
            function: { name: second.function.name, arguments: "" },
          },
        ]),
        toolCallChunk([
          {
            index: 0,
            function: { arguments: firstArgs.slice(cut(firstArgs)) },
          },
        ]),
        toolCallChunk([{ index: 1, function: { arguments: secondArgs } }]),
      ]);

      expect(getToolCallOutput(fragments)).toEqual({
        tool_calls: [expectedCall(first), expectedCall(second)],
      });
    });

    it("keeps every tool call carried by a single chunk", () => {
      const first = callFor(0);
      const second = callFor(1);

      const fragments = collectToolCalls([toolCallChunk([first, second])]);

      expect(getToolCallOutput(fragments)).toEqual({
        tool_calls: [expectedCall(first), expectedCall(second)],
      });
    });

    it("keeps streamed text next to the tool calls", () => {
      const call = callFor(0);
      const fragments = collectToolCalls([toolCallChunk([call])]);

      expect(
        buildStreamOutput(["Checking ", "the weather."], fragments)
      ).toEqual({
        message: "Checking the weather.",
        tool_calls: [expectedCall(call)],
      });
    });

    it("orders tool calls by index when fragments arrive out of order", () => {
      const first = callFor(0);
      const second = callFor(1);

      const fragments = collectToolCalls([
        toolCallChunk([second]),
        toolCallChunk([first]),
      ]);

      expect(getToolCallOutput(fragments)).toEqual({
        tool_calls: [expectedCall(first), expectedCall(second)],
      });
    });

    it("keeps the text of a chunk that also carries tool calls", () => {
      const call = callFor(0);
      const text = `text_${crypto.randomUUID()}`;
      const chunk = toolCallChunk([call]);
      chunk.choices[0].delta.content = text;

      expect(parseChunk(chunk)).toEqual({
        isToolCall: true,
        data: [call],
        text,
      });
    });

    it("returns only the message for a text stream", () => {
      const first = crypto.randomUUID();
      const second = crypto.randomUUID();

      expect(buildStreamOutput([first, second], [])).toEqual({
        message: `${first}${second}`,
      });
    });
  });
});
