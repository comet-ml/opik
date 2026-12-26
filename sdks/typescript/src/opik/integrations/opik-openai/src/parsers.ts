import type OpenAI from "openai";
import { logger } from "opik";
import { flattenObject, filterNumericValues } from "./utils";

type ModelParameter =
  | "frequency_penalty"
  | "logit_bias"
  | "logprobs"
  | "max_tokens"
  | "n"
  | "presence_penalty"
  | "seed"
  | "stop"
  | "stream"
  | "temperature"
  | "top_p"
  | "user"
  | "response_format"
  | "top_logprobs";

type ChatCompletionParameter =
  | "messages"
  | "function_call"
  | "functions"
  | "tools"
  | "tool_choice";

interface ParsedOpenAIArguments {
  model: string | undefined;
  input: Record<string, unknown>;
  modelParameters: Record<string, unknown>;
}

interface CompletionUsageObject<T> {
  usage: T;
}

type ToolCallDelta =
  OpenAI.Chat.Completions.ChatCompletionChunk.Choice.Delta.ToolCall;

type ChunkResult =
  | { isToolCall: false; data: string }
  | {
      isToolCall: true;
      data: ToolCallDelta[];
      text: string;
    };

interface StreamedToolCall {
  id?: string;
  type?: string;
  function: {
    name: string;
    arguments: string;
  };
}

interface StreamedChoice {
  isText: boolean;
  textChunks: string[];
  toolCallChunks: ToolCallDelta[];
  finishReason: string | null;
}

export type StreamedChoices = Map<number, StreamedChoice>;

interface ModelMetadataResult {
  model: string | undefined;
  modelParameters: Record<string, unknown> | undefined;
  metadata: Record<string, unknown> | undefined;
}

export const parseInputArgs = (
  args: Record<string, unknown>
): ParsedOpenAIArguments => {
  return {
    model: args.model as string | undefined,
    input: parseInputFormat(args),
    modelParameters: extractModelParameters(args),
  };
};

const extractModelParameters = (
  args: Record<string, unknown>
): Record<string, unknown> => {
  const parameterNames: readonly ModelParameter[] = [
    "frequency_penalty",
    "logit_bias",
    "logprobs",
    "max_tokens",
    "n",
    "presence_penalty",
    "seed",
    "stop",
    "stream",
    "temperature",
    "top_p",
    "user",
    "response_format",
    "top_logprobs",
  ] as const;

  return parameterNames.reduce<Record<string, unknown>>(
    (params, name) =>
      args[name] !== undefined ? { ...params, [name]: args[name] } : params,
    {}
  );
};

const parseInputFormat = (
  args: Record<string, unknown>
): Record<string, unknown> => {
  if (isChatCompletionFormat(args)) {
    return extractChatCompletionParams(args);
  }

  if ("prompt" in args) {
    return { prompt: args.prompt };
  }

  if ("questions" in args) {
    return { input: args.input, questions: args.questions };
  }

  if ("input" in args) {
    return parseInputField(args.input);
  }

  return {};
};

const isChatCompletionFormat = (args: Record<string, unknown>): boolean => {
  return Boolean(
    args &&
      typeof args === "object" &&
      !Array.isArray(args) &&
      "messages" in args
  );
};

const extractChatCompletionParams = (
  args: Record<string, unknown>
): Record<string, unknown> => {
  const chatParams: readonly ChatCompletionParameter[] = [
    "messages",
    "function_call",
    "functions",
    "tools",
    "tool_choice",
  ] as const;

  return chatParams.reduce<Record<string, unknown>>(
    (params, name) =>
      name in args ? { ...params, [name]: args[name] } : params,
    {}
  );
};

const parseInputField = (input: unknown): Record<string, unknown> => {
  const isValidObject =
    typeof input === "object" && input !== null && !Array.isArray(input);

  return isValidObject ? (input as Record<string, unknown>) : { input };
};

export const parseCompletionOutput = (
  res: unknown
): Record<string, unknown> | undefined => {
  if (isOutputTextFormat(res)) {
    return { content: res["output_text"] };
  }

  if (isOutputArrayFormat(res)) {
    const output = res["output"] as unknown[];
    const parsedOutput = parseOutputArray(output);

    if (parsedOutput === null) {
      return undefined;
    }

    return Array.isArray(parsedOutput)
      ? { outputs: parsedOutput }
      : (parsedOutput as Record<string, unknown>);
  }

  if (isChoicesFormat(res)) {
    if (res.choices.length > 1) {
      return { choices: res.choices };
    }

    const extracted = extractFromChoices(res);
    return typeof extracted === "string"
      ? { content: extracted }
      : (extracted as Record<string, unknown>);
  }

  if (isEmbeddingDataFormat(res)) {
    return extractEmbeddingOutput(res);
  }

  if (isAnswersFormat(res)) {
    return { answers: res.answers };
  }

  return undefined;
};

const isAnswersFormat = (res: unknown): res is { answers: unknown[] } => {
  return Boolean(
    typeof res === "object" &&
      res !== null &&
      "answers" in res &&
      Array.isArray(res["answers"])
  );
};

const isOutputTextFormat = (res: unknown): res is { output_text: string } => {
  return Boolean(
    res instanceof Object &&
      "output_text" in res &&
      typeof res["output_text"] === "string" &&
      res["output_text"] !== ""
  );
};

const isOutputArrayFormat = (res: unknown): res is { output: unknown[] } => {
  return Boolean(
    typeof res === "object" &&
      res !== null &&
      "output" in res &&
      Array.isArray(res["output"])
  );
};

const parseOutputArray = (
  output: unknown[]
): unknown[] | Record<string, unknown> | null => {
  if (output.length > 1) {
    return output;
  }
  if (
    output.length === 1 &&
    typeof output[0] === "object" &&
    output[0] !== null
  ) {
    return output[0] as Record<string, unknown>;
  }
  if (output.length === 1) {
    return { content: output[0] };
  }
  return null;
};

const isChoicesFormat = (
  res: unknown
): res is { choices: Array<Record<string, unknown>> } => {
  return Boolean(
    res instanceof Object &&
      "choices" in res &&
      Array.isArray(res.choices) &&
      res.choices.length > 0
  );
};

const extractFromChoices = (res: {
  choices: Array<Record<string, unknown>>;
}): Record<string, unknown> | string => {
  const firstChoice = res.choices[0];

  if (
    "message" in firstChoice &&
    typeof firstChoice.message === "object" &&
    firstChoice.message !== null
  ) {
    return firstChoice.message as Record<string, unknown>;
  }

  return "text" in firstChoice && firstChoice.text
    ? String(firstChoice.text)
    : "";
};

interface EmbeddingObject {
  embedding: number[];
  index: number;
  object?: string;
}

interface EmbeddingResponse {
  data: EmbeddingObject[];
  model?: string;
  object?: string;
}

const isEmbeddingDataFormat = (res: unknown): res is EmbeddingResponse => {
  if (
    !res ||
    typeof res !== "object" ||
    !("data" in res) ||
    !Array.isArray((res as { data: unknown }).data)
  ) {
    return false;
  }

  const data = (res as { data: unknown[] }).data;
  if (data.length === 0) {
    return false;
  }

  const firstItem = data[0];
  return (
    typeof firstItem === "object" &&
    firstItem !== null &&
    "embedding" in firstItem &&
    Array.isArray((firstItem as { embedding: unknown }).embedding)
  );
};

const EMBEDDING_TRUNCATE_LENGTH = 5;

const extractEmbeddingOutput = (
  res: EmbeddingResponse
): Record<string, unknown> => {
  const embeddings = res.data.map((item) => {
    const embedding = item.embedding;
    const truncated =
      embedding.length > EMBEDDING_TRUNCATE_LENGTH
        ? [...embedding.slice(0, EMBEDDING_TRUNCATE_LENGTH), "..."]
        : embedding;

    return {
      embedding: truncated,
      index: item.index,
      dimensions: embedding.length,
    };
  });

  return { embeddings };
};

export const parseUsage = (
  res: unknown
): Record<string, number> | undefined => {
  if (hasCompletionUsage(res)) {
    return {
      completion_tokens: res.usage.completion_tokens,
      prompt_tokens: res.usage.prompt_tokens,
      total_tokens: res.usage.total_tokens,
      ...filterNumericValues(flattenObject(res.usage, "original_usage")),
    };
  }

  if (hasResponseUsage(res)) {
    const webSearchRequests = countBillableWebSearchRequests(res);
    return {
      completion_tokens: res.usage.output_tokens,
      prompt_tokens: res.usage.input_tokens,
      total_tokens: res.usage.total_tokens,
      ...filterNumericValues(flattenObject(res.usage, "original_usage")),
      // Logged as `web_search_requests`, so a custom rate on that key prices
      // the searches.
      ...(webSearchRequests > 0
        ? { "original_usage.web_search_requests": webSearchRequests }
        : {}),
    };
  }

  if (hasEmbeddingUsage(res)) {
    return {
      completion_tokens: 0,
      prompt_tokens: res.usage.prompt_tokens,
      total_tokens: res.usage.total_tokens,
      ...filterNumericValues(flattenObject(res.usage, "original_usage")),
    };
  }

  return undefined;
};

const hasCompletionUsage = (
  obj: unknown
): obj is CompletionUsageObject<OpenAI.CompletionUsage> => {
  if (
    !obj ||
    typeof obj !== "object" ||
    !("usage" in obj) ||
    !obj.usage ||
    typeof obj.usage !== "object"
  ) {
    return false;
  }

  const usage = obj.usage as Record<string, unknown>;

  return (
    typeof usage.prompt_tokens === "number" &&
    typeof usage.completion_tokens === "number" &&
    typeof usage.total_tokens === "number"
  );
};

const hasResponseUsage = (
  obj: unknown
): obj is CompletionUsageObject<OpenAI.Responses.ResponseUsage> => {
  if (
    !obj ||
    typeof obj !== "object" ||
    !("usage" in obj) ||
    !obj.usage ||
    typeof obj.usage !== "object"
  ) {
    return false;
  }

  const usage = obj.usage as Record<string, unknown>;

  return (
    typeof usage.total_tokens === "number" &&
    typeof usage.input_tokens === "number" &&
    typeof usage.output_tokens === "number"
  );
};

interface WebSearchResponseFields {
  tool_usage?: { web_search?: { num_requests?: unknown } } | null;
  output?: unknown;
}

const countBillableWebSearchRequests = (res: object): number => {
  const { tool_usage, output } = res as WebSearchResponseFields;
  const numRequests = tool_usage?.web_search?.num_requests;
  if (typeof numRequests === "number") {
    return numRequests;
  }

  // Older responses have no `tool_usage`. Only `search` actions are billed:
  // `open_page` and `find_in_page` are free.
  if (!Array.isArray(output)) {
    return 0;
  }
  return output.filter(
    (item) => item?.type === "web_search_call" && item.action?.type === "search"
  ).length;
};

interface EmbeddingUsage {
  prompt_tokens: number;
  total_tokens: number;
}

const hasEmbeddingUsage = (
  obj: unknown
): obj is CompletionUsageObject<EmbeddingUsage> => {
  if (
    !obj ||
    typeof obj !== "object" ||
    !("usage" in obj) ||
    !obj.usage ||
    typeof obj.usage !== "object"
  ) {
    return false;
  }

  const usage = obj.usage as Record<string, unknown>;

  // Embedding usage has prompt_tokens and total_tokens, but NO completion_tokens
  return (
    typeof usage.prompt_tokens === "number" &&
    typeof usage.total_tokens === "number" &&
    !("completion_tokens" in usage)
  );
};

export const parseChunk = (rawChunk: unknown): ChunkResult => {
  const _chunk = rawChunk as
    | OpenAI.ChatCompletionChunk
    | OpenAI.Completions.Completion;
  const chunkData = _chunk?.choices?.[0];

  try {
    if (isToolCallDelta(chunkData)) {
      return {
        isToolCall: true,
        data: chunkData.delta.tool_calls,
        text: chunkData.delta.content || "",
      };
    }

    if (isDeltaChunk(chunkData)) {
      return {
        isToolCall: false,
        data: chunkData.delta?.content || "",
      };
    }

    if (isTextChunk(chunkData)) {
      return {
        isToolCall: false,
        data: chunkData.text || "",
      };
    }
  } catch (e) {
    logger.debug(`Error parsing chunk: ${e}`);
  }

  return { isToolCall: false, data: "" };
};

const isToolCallDelta = (
  chunkData: unknown
): chunkData is {
  delta: {
    content?: string | null;
    tool_calls: OpenAI.Chat.Completions.ChatCompletionChunk.Choice.Delta.ToolCall[];
  };
} => {
  return Boolean(
    chunkData &&
      typeof chunkData === "object" &&
      "delta" in chunkData &&
      chunkData.delta &&
      typeof chunkData.delta === "object" &&
      "tool_calls" in chunkData.delta &&
      Array.isArray(chunkData.delta.tool_calls) &&
      chunkData.delta.tool_calls.length > 0
  );
};

const isDeltaChunk = (
  chunkData: unknown
): chunkData is {
  delta: { content?: string };
} => {
  return Boolean(
    chunkData && typeof chunkData === "object" && "delta" in chunkData
  );
};

const isTextChunk = (
  chunkData: unknown
): chunkData is {
  text?: string;
} => {
  return Boolean(
    chunkData && typeof chunkData === "object" && "text" in chunkData
  );
};

export const getToolCallOutput = (
  toolCallChunks: ToolCallDelta[]
): { tool_calls: StreamedToolCall[] } => {
  // Parallel calls stream as fragments of several calls; `index` says which call each continues.
  const toolCalls = new Map<number, StreamedToolCall>();

  for (const chunk of toolCallChunks) {
    const index = chunk.index ?? 0;
    const toolCall = toolCalls.get(index) ?? {
      function: { name: "", arguments: "" },
    };

    if (chunk.id) toolCall.id = chunk.id;
    if (chunk.type) toolCall.type = chunk.type;
    if (chunk.function?.name) toolCall.function.name = chunk.function.name;
    toolCall.function.arguments += chunk.function?.arguments || "";

    toolCalls.set(index, toolCall);
  }

  return {
    tool_calls: [...toolCalls.entries()]
      .sort(([left], [right]) => left - right)
      .map(([, toolCall]) => toolCall),
  };
};

export const buildStreamOutput = (
  textChunks: string[],
  toolCallChunks: ToolCallDelta[]
):
  | { message: string }
  | { message?: string; tool_calls: StreamedToolCall[] } => {
  const message = textChunks.join("");
  if (toolCallChunks.length === 0) {
    return { message };
  }

  return {
    ...(message ? { message } : {}),
    ...getToolCallOutput(toolCallChunks),
  };
};

// With `n` > 1 the deltas of the choices arrive interleaved; `index` says which
// choice each one continues.
export const addChunkToChoices = (
  streamedChoices: StreamedChoices,
  rawChunk: unknown
): void => {
  const { choices } = (rawChunk ?? {}) as Partial<OpenAI.ChatCompletionChunk>;
  if (!Array.isArray(choices)) return;

  for (const choice of choices) {
    const index = choice?.index ?? 0;
    const streamed = streamedChoices.get(index) ?? {
      isText: isTextChunk(choice),
      textChunks: [],
      toolCallChunks: [],
      finishReason: null,
    };

    const parsed = parseChunk({ choices: [choice] });
    streamed.textChunks.push(parsed.isToolCall ? parsed.text : parsed.data);
    if (parsed.isToolCall) streamed.toolCallChunks.push(...parsed.data);
    streamed.finishReason = choice?.finish_reason ?? streamed.finishReason;

    streamedChoices.set(index, streamed);
  }
};

// A stream can stop before all `n` choices have started, and a legacy completion
// returns several without `n` when it has several prompts, so check both.
export const buildChoicesOutput = (
  streamedChoices: StreamedChoices,
  requestedChoices: number
): Record<string, unknown> => {
  if (requestedChoices < 2 && streamedChoices.size < 2) {
    const [choice] = streamedChoices.values();
    return buildStreamOutput(
      choice?.textChunks ?? [],
      choice?.toolCallChunks ?? []
    );
  }

  // Like the `choices` of a call that is not streamed, but without fields such
  // as `logprobs` and `refusal`.
  return {
    choices: [...streamedChoices.entries()]
      .sort(([left], [right]) => left - right)
      .map(([index, choice]) => {
        const text = choice.textChunks.join("");
        const { finishReason } = choice;
        if (choice.isText) return { index, text, finish_reason: finishReason };

        const message = {
          role: "assistant",
          content: text || null,
          ...(choice.toolCallChunks.length > 0
            ? getToolCallOutput(choice.toolCallChunks)
            : {}),
        };
        return { index, message, finish_reason: finishReason };
      }),
  };
};

export const parseModelDataFromResponse = (
  res: unknown
): ModelMetadataResult => {
  if (typeof res !== "object" || res === null) {
    return {
      model: undefined,
      modelParameters: undefined,
      metadata: undefined,
    };
  }

  const model = isModelField(res) ? res.model : undefined;
  const modelParameters = extractModelParametersFromResponse(res);
  const metadata = extractMetadataFromResponse(res);

  return {
    model,
    modelParameters:
      Object.keys(modelParameters).length > 0 ? modelParameters : undefined,
    metadata: Object.keys(metadata).length > 0 ? metadata : undefined,
  };
};

const isModelField = (res: object): res is { model: string } => {
  return "model" in res && typeof res.model === "string";
};

const extractModelParametersFromResponse = (
  res: object
): Record<string, unknown> => {
  const modelParamKeys = [
    "max_output_tokens",
    "parallel_tool_calls",
    "store",
    "temperature",
    "tool_choice",
    "top_p",
    "truncation",
    "user",
  ] as const;

  return extractFieldsFromResponse(res, modelParamKeys);
};

const extractMetadataFromResponse = (res: object): Record<string, unknown> => {
  const metadataKeys = [
    "reasoning",
    "incomplete_details",
    "instructions",
    "previous_response_id",
    "tools",
    "metadata",
    "status",
    "error",
  ] as const;

  return extractFieldsFromResponse(res, metadataKeys);
};

const extractFieldsFromResponse = <T extends string>(
  res: object,
  keys: readonly T[]
): Record<string, unknown> => {
  const result: Record<string, unknown> = {};

  for (const key of keys) {
    if (key in res && res[key as keyof typeof res] != null) {
      result[key] = res[key as keyof typeof res];
    }
  }

  return result;
};
