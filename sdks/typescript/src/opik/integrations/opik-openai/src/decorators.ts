import type OpenAI from "openai";

import {
  buildStreamOutput,
  parseChunk,
  parseCompletionOutput,
  parseInputArgs,
  parseUsage,
  parseModelDataFromResponse,
} from "./parsers";
import {
  GenericMethod,
  isAsyncIterable,
  ObservationData,
  OpikParent,
  TrackOpikConfig,
} from "./types";
import { Opik, OpikSpanType } from "opik";

const handleError = (
  error: Error,
  rootTracer: OpikParent,
  observationData: ObservationData,
  { hasUserProvidedParent }: { hasUserProvidedParent: boolean | undefined }
): void => {
  rootTracer.span({
    ...observationData,
    endTime: new Date(),
    type: OpikSpanType.Llm,
    errorInfo: {
      message: error.message,
      exceptionType: error.name,
      traceback: error.stack ?? "",
    },
  });
  // A parent passed in by the caller stays open: the caller ends it.
  if (!hasUserProvidedParent) {
    rootTracer.end();
  }
};

type TracingConfig = TrackOpikConfig &
  Required<{ generationName: string; client: Opik }>;

export const withTracing = <T extends GenericMethod>(
  tracedMethod: T,
  config: TracingConfig
): ((
  ...args: Parameters<T>
) => Promise<ReturnType<T>> | ReturnType<T> | AsyncIterable<unknown>) => {
  return (...args) => wrapMethod(tracedMethod, config, ...args);
};

const wrapMethod = <T extends GenericMethod>(
  tracedMethod: T,
  config: TracingConfig,
  ...args: Parameters<T>
): Promise<ReturnType<T>> | ReturnType<T> | AsyncIterable<unknown> => {
  const { tags = [], ...configMetadata } = config?.traceMetadata ?? {};

  const { model, input, modelParameters } = parseInputArgs(
    args[0] as unknown as Record<string, unknown>
  );

  const finalMetadata = {
    ...configMetadata,
    ...modelParameters,
    model,
  };

  const observationData = {
    model,
    input,
    provider: "openai",
    name: config.generationName,
    tags,
    startTime: new Date(),
    metadata: finalMetadata,
  };

  let rootTracer: OpikParent;

  const hasUserProvidedParent = Boolean(config?.parent);

  if (config?.parent) {
    rootTracer = config.parent;
  } else {
    rootTracer = config.client.trace(observationData);
  }

  try {
    const res = tracedMethod(...args);

    if (isToolRunner(res)) {
      return traceToolRunner(
        res,
        rootTracer,
        hasUserProvidedParent,
        observationData
      ) as ReturnType<T>;
    }

    const chunkEvent = getChunkEvent(res);
    if (chunkEvent) {
      return traceEventStream(
        res as EventStream,
        chunkEvent,
        createStreamTracer(rootTracer, hasUserProvidedParent, observationData)
      ) as ReturnType<T>;
    }

    if (isAsyncIterable(res)) {
      return wrapAsyncIterable(
        res,
        rootTracer,
        hasUserProvidedParent,
        observationData
      );
    }

    if (res instanceof Promise) {
      const wrappedPromise = res
        .then((result) => {
          if (isAsyncIterable(result)) {
            return keepStream(
              result,
              wrapAsyncIterable(
                result,
                rootTracer,
                hasUserProvidedParent,
                observationData
              )
            );
          }

          const output = parseCompletionOutput(result);
          const usage = parseUsage(result);
          const { model: modelFromResponse, metadata: metadataFromResponse } =
            parseModelDataFromResponse(result);

          const latestMetadata = {
            ...observationData.metadata,
            ...metadataFromResponse,
            usage,
            model: modelFromResponse || observationData.model,
          };

          rootTracer.span({
            ...observationData,
            output,
            endTime: new Date(),
            usage,
            model: modelFromResponse || observationData.model,
            type: OpikSpanType.Llm,
            metadata: latestMetadata,
          });

          if (!hasUserProvidedParent) {
            rootTracer.update({ output, endTime: new Date() });
          }

          return result;
        })
        .catch((err) => {
          handleError(err, rootTracer, observationData, {
            hasUserProvidedParent,
          });
          throw err;
        });

      return keepWithResponse(res, wrappedPromise);
    }

    return res as ReturnType<T>;
  } catch (error) {
    handleError(error as Error, rootTracer, observationData, {
      hasUserProvidedParent,
    });
    throw error;
  }
};

type WithResponse = () => Promise<{
  response: Response;
  request_id?: string | null;
}>;

// OpenAI methods return an APIPromise, whose `withResponse()` gives the raw
// HTTP response next to the data. `.then()` returns a plain Promise without
// it, so add it back on the traced promise.
const keepWithResponse = <P extends Promise<unknown>>(
  original: Promise<unknown> & { withResponse?: WithResponse },
  traced: P
): P => {
  const withResponse = original.withResponse?.bind(original);
  if (!withResponse) {
    return traced;
  }

  return Object.assign(traced, {
    withResponse: async () => {
      const [data, { response, request_id }] = await Promise.all([
        traced,
        withResponse(),
      ]);
      return { data, response, request_id };
    },
  });
};

type StreamClass = new (
  iterator: () => AsyncIterator<unknown>,
  controller: AbortController
) => AsyncIterable<unknown>;

// `create({ stream: true })` resolves to an OpenAI `Stream`, which also has
// `controller`, `tee()` and `toReadableStream()`. Return a stream of the same
// class that reads the traced chunks, so those keep working and stay traced.
const keepStream = (
  original: AsyncIterable<unknown>,
  traced: AsyncIterable<unknown>
): AsyncIterable<unknown> => {
  const { controller, tee } = original as {
    controller?: unknown;
    tee?: unknown;
  };
  if (!(controller instanceof AbortController) || typeof tee !== "function") {
    return traced;
  }

  const OpenAIStream = original.constructor as StreamClass;
  return new OpenAIStream(() => traced[Symbol.asyncIterator](), controller);
};

type ChunkUsage =
  | OpenAI.CompletionUsage
  | OpenAI.Responses.ResponseUsage
  | undefined
  | null;

// A Responses stream's usage is read from its whole response, which also
// carries the web searches to count.
type UsageSource = { usage: ChunkUsage };

const processResponseChunk = (
  rawChunk: unknown,
  observationData: ObservationData
): {
  output?: Record<string, unknown>;
  usageSource?: UsageSource;
  chunkData: ReturnType<typeof parseChunk>;
  updatedObservationData: ObservationData;
} => {
  let output;
  let usageSource: UsageSource | undefined = undefined;
  const updatedObservationData = { ...observationData };

  if (typeof rawChunk === "object" && rawChunk && "response" in rawChunk) {
    const result = rawChunk["response"];
    output = parseCompletionOutput(result);

    const {
      model: modelFromResponse,
      modelParameters: modelParametersFromResponse,
      metadata: metadataFromResponse,
    } = parseModelDataFromResponse(result);

    updatedObservationData.model = modelFromResponse ?? observationData.model;
    updatedObservationData.metadata = {
      ...observationData.metadata,
      ...modelParametersFromResponse,
      ...metadataFromResponse,
    };

    if (typeof result === "object" && result && "usage" in result) {
      usageSource = result as UsageSource;
    }
  }

  if (typeof rawChunk === "object" && rawChunk != null && "usage" in rawChunk) {
    usageSource = rawChunk as UsageSource;
  }

  const chunkData = parseChunk(rawChunk);

  return {
    output,
    usageSource,
    chunkData,
    updatedObservationData,
  };
};

type StreamTracer = {
  addChunk: (rawChunk: unknown) => void;
  fail: (error: Error) => void;
  finish: () => void;
};

// Builds the span of a streamed call from its chunks.
const createStreamTracer = (
  rootTracer: OpikParent,
  hasUserProvidedParent: boolean | undefined,
  initialObservationData: ObservationData
): StreamTracer => {
  let textChunks: string[] = [];
  let toolCallChunks: OpenAI.Chat.Completions.ChatCompletionChunk.Choice.Delta.ToolCall[] =
    [];
  let usageSource: UsageSource | undefined = undefined;
  let outputFromChunks: Record<string, unknown> | null = null;
  let observationData = { ...initialObservationData };

  return {
    addChunk: (rawChunk) => {
      const {
        output,
        usageSource: chunkUsageSource,
        chunkData,
        updatedObservationData,
      } = processResponseChunk(rawChunk, observationData);

      if (output) outputFromChunks = output;
      if (chunkUsageSource?.usage) usageSource = chunkUsageSource;
      observationData = updatedObservationData;

      if (chunkData.isToolCall) {
        toolCallChunks = [...toolCallChunks, ...chunkData.data];
        if (chunkData.text) textChunks = [...textChunks, chunkData.text];
      } else {
        textChunks = [...textChunks, chunkData.data as string];
      }
    },
    fail: (error) =>
      handleError(error, rootTracer, observationData, {
        hasUserProvidedParent,
      }),
    finish: () => {
      const finalOutput =
        outputFromChunks ?? buildStreamOutput(textChunks, toolCallChunks);

      const usageData = parseUsage(usageSource);

      rootTracer.span({
        ...observationData,
        output: finalOutput,
        endTime: new Date(),
        type: OpikSpanType.Llm,
        usage: usageData,
      });

      if (!hasUserProvidedParent) {
        rootTracer.update({ output: finalOutput, endTime: new Date() });
      }
    },
  };
};

function wrapAsyncIterable<T>(
  iterable: AsyncIterable<unknown>,
  rootTracer: OpikParent,
  hasUserProvidedParent: boolean | undefined,
  initialObservationData: ObservationData
): AsyncIterable<T> {
  async function* tracedOutputGenerator(): AsyncGenerator<
    unknown,
    void,
    unknown
  > {
    const tracer = createStreamTracer(
      rootTracer,
      hasUserProvidedParent,
      initialObservationData
    );
    let failed = false;

    try {
      for await (const rawChunk of iterable) {
        tracer.addChunk(rawChunk);
        yield rawChunk;
      }
    } catch (error) {
      failed = true;
      tracer.fail(error as Error);
      throw error;
    } finally {
      // Also runs when the caller stops reading early (`break`), so the span
      // keeps what was streamed up to that point.
      if (!failed) {
        tracer.finish();
      }
    }
  }

  return tracedOutputGenerator() as AsyncIterable<T>;
}

type EventStream = {
  on: (event: string, listener: (chunk: unknown) => void) => unknown;
  done: () => Promise<void>;
  errored: boolean;
  aborted: boolean;
};

// `chat.completions.stream()` returns a ChatCompletionStream and
// `responses.stream()` a ResponseStream. Name the event that carries each
// chunk of these streams.
const getChunkEvent = (res: unknown): "chunk" | "event" | undefined => {
  if (!isAsyncIterable(res)) return undefined;

  const stream = res as unknown as Record<string, unknown>;
  if (typeof stream.on !== "function" || typeof stream.done !== "function") {
    return undefined;
  }
  if (typeof stream.finalChatCompletion === "function") return "chunk";
  if (typeof stream.finalResponse === "function") return "event";
  return undefined;
};

// These streams also have `on()`, `finalChatCompletion()`, `finalResponse()`
// and more, and they read the whole response even when nobody iterates them.
// Return the stream as is and trace it from its events.
const traceEventStream = (
  stream: EventStream,
  chunkEvent: string,
  tracer: StreamTracer
): EventStream => {
  stream.on(chunkEvent, (chunk) => tracer.addChunk(chunk));
  stream.on("end", () => {
    // `end` also follows an abort, as on `break`, which keeps what was
    // streamed. A failed stream's error is read from `done()`, because an
    // `error` listener would stop it from surfacing when the caller has no
    // error handler.
    if (stream.errored && !stream.aborted) {
      stream.done().catch((error) => tracer.fail(error as Error));
      return;
    }
    tracer.finish();
  });
  return stream;
};

type ToolRunner = EventStream & {
  messages: unknown[];
};

// `chat.completions.runTools()` returns a ChatCompletionRunner (or a
// ChatCompletionStreamingRunner with `stream: true`). It is not a Promise, and
// it makes its model calls through the untracked client, so it is traced from
// its events. Only the runner classes have a static `runTools`.
const isToolRunner = (res: unknown): res is ToolRunner => {
  if (res == null || typeof res !== "object") return false;

  const runner = res as Record<string, unknown>;
  return (
    typeof runner.on === "function" &&
    typeof runner.done === "function" &&
    Array.isArray(runner.messages) &&
    typeof (res.constructor as { runTools?: unknown })?.runTools === "function"
  );
};

// Logs one LLM span per model call the runner makes, then ends the trace with
// the last answer.
const traceToolRunner = (
  runner: ToolRunner,
  rootTracer: OpikParent,
  hasUserProvidedParent: boolean | undefined,
  observationData: ObservationData
): ToolRunner => {
  let startTime = observationData.startTime;
  let lastOutput: Record<string, unknown> | undefined;

  runner.on("chatCompletion", (completion) => {
    const output = parseCompletionOutput(completion);
    const usage = parseUsage(completion);
    const { model: modelFromResponse, metadata: metadataFromResponse } =
      parseModelDataFromResponse(completion);
    const model = modelFromResponse || observationData.model;

    rootTracer.span({
      ...observationData,
      // `messages` holds what this call sent: the reply is added after the event.
      input: { ...observationData.input, messages: [...runner.messages] },
      output,
      startTime,
      endTime: new Date(),
      usage,
      model,
      type: OpikSpanType.Llm,
      metadata: {
        ...observationData.metadata,
        ...metadataFromResponse,
        usage,
        model,
      },
    });

    lastOutput = output;
  });

  // The next model call starts once the last tool result is in, so the time
  // a tool takes is not counted as model latency.
  runner.on("message", (message) => {
    if ((message as { role?: string }).role === "tool") {
      startTime = new Date();
    }
  });

  runner.on("end", () => {
    // Same as traceEventStream: read a failure from `done()` so it still
    // surfaces when the caller has no error handler.
    if (runner.errored && !runner.aborted) {
      runner.done().catch((error) =>
        handleError(
          error as Error,
          rootTracer,
          {
            ...observationData,
            input: { ...observationData.input, messages: [...runner.messages] },
            startTime,
          },
          { hasUserProvidedParent }
        )
      );
      return;
    }

    if (!hasUserProvidedParent) {
      rootTracer.update({ output: lastOutput, endTime: new Date() });
    }
  });

  return runner;
};
