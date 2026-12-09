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
  hasUserProvidedParent: boolean,
  observationData: ObservationData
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
          handleError(err, rootTracer, hasUserProvidedParent, observationData);
          throw err;
        });

      return keepWithResponse(res, wrappedPromise);
    }

    return res as ReturnType<T>;
  } catch (error) {
    handleError(
      error as Error,
      rootTracer,
      hasUserProvidedParent,
      observationData
    );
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

const processResponseChunk = (
  rawChunk: unknown,
  observationData: ObservationData
): {
  output?: Record<string, unknown>;
  usage: ChunkUsage;
  chunkData: ReturnType<typeof parseChunk>;
  updatedObservationData: ObservationData;
} => {
  let output;
  let usage: ChunkUsage = undefined;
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
      usage = result.usage as ChunkUsage;
    }
  }

  if (typeof rawChunk === "object" && rawChunk != null && "usage" in rawChunk) {
    usage = rawChunk.usage as OpenAI.CompletionUsage;
  }

  const chunkData = parseChunk(rawChunk);

  return {
    output,
    usage,
    chunkData,
    updatedObservationData,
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
    let textChunks: string[] = [];
    let toolCallChunks: OpenAI.Chat.Completions.ChatCompletionChunk.Choice.Delta.ToolCall[] =
      [];
    let completionStartTime: Date | null = null;
    let usage: ChunkUsage = undefined;
    let outputFromChunks = null;
    let observationData = { ...initialObservationData };
    let failed = false;

    try {
      for await (const rawChunk of iterable) {
        completionStartTime = completionStartTime ?? new Date();

        const {
          output,
          usage: chunkUsage,
          chunkData,
          updatedObservationData,
        } = processResponseChunk(rawChunk, observationData);

        if (output) outputFromChunks = output;
        if (chunkUsage) usage = chunkUsage;
        observationData = updatedObservationData;

        if (chunkData.isToolCall) {
          toolCallChunks = [...toolCallChunks, ...chunkData.data];
          if (chunkData.text) textChunks = [...textChunks, chunkData.text];
        } else {
          textChunks = [...textChunks, chunkData.data as string];
        }

        yield rawChunk;
      }
    } catch (error) {
      failed = true;
      handleError(
        error as Error,
        rootTracer,
        hasUserProvidedParent ?? false,
        observationData
      );
      throw error;
    } finally {
      // Also runs when the caller stops reading early (`break`), so the span
      // keeps what was streamed up to that point.
      if (!failed) {
        const finalOutput =
          outputFromChunks ?? buildStreamOutput(textChunks, toolCallChunks);

        const usageData = parseUsage({ usage });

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
      }
    }
  }

  return tracedOutputGenerator() as AsyncIterable<T>;
}
