import { OpikSpanType } from "opik";
import type {
  GenericMethod,
  ObservationData,
  OpikParent,
  TracingConfig,
  GeminiFunctionCall,
  GeminiResponse,
} from "./types";
import {
  aggregateStreamCandidates,
  parseCompletionOutput,
  parseInputArgs,
  parseModelDataFromResponse,
  parseUsage,
} from "./parsers";
import { isAsyncIterable } from "./utils";

/**
 * Main tracing wrapper for Gemini SDK methods
 * Handles sync, Promise, and AsyncIterable responses
 */
export const withTracing = <T extends GenericMethod>(
  tracedMethod: T,
  config: TracingConfig
): ((...args: Parameters<T>) => ReturnType<T>) => {
  return (...args: Parameters<T>): ReturnType<T> => {
    // 1. Parse input arguments
    // Methods whose first argument is absent (e.g. models.list()) or a string id
    // are not model calls. Coerce a non-object first argument to {} so
    // parseInputArgs never reads .model off undefined or runs `"contents" in <string>`.
    const firstArg = args[0];
    const parsedArg =
      firstArg !== null &&
      typeof firstArg === "object" &&
      !Array.isArray(firstArg)
        ? (firstArg as Record<string, unknown>)
        : {};
    const { model, input, modelParameters } = parseInputArgs(parsedArg);

    // 2. Build initial observation data (use dynamic provider from config)
    const { tags = [], ...configMetadata } = config?.traceMetadata ?? {};
    const observationData: ObservationData = {
      name: config.generationName,
      startTime: new Date(),
      input,
      model,
      provider: config.provider,
      metadata: {
        ...configMetadata,
        ...modelParameters,
      },
      tags: ["genai", ...tags],
    };

    // 3. Create trace or span
    let rootTracer: OpikParent;
    const hasUserProvidedParent = Boolean(config?.parent);

    if (config?.parent) {
      rootTracer = config.parent;
    } else {
      rootTracer = config.client.trace(observationData);
    }

    try {
      // 4. Execute original method
      const res = tracedMethod(...args);

      // 5. Handle streaming (async iterable)
      if (isAsyncIterable(res)) {
        return wrapAsyncIterable(
          res,
          rootTracer,
          hasUserProvidedParent,
          observationData
        ) as ReturnType<T>;
      }

      // 6. Handle Promise responses
      if (res instanceof Promise) {
        const wrappedPromise = res
          .then((result) => {
            // Check if Promise resolves to async iterable
            if (isAsyncIterable(result)) {
              return wrapAsyncIterable(
                result,
                rootTracer,
                hasUserProvidedParent,
                observationData
              );
            }

            // Handle sync response
            const output = parseCompletionOutput(result);
            const usage = parseUsage(result);
            const { model: modelFromResponse, metadata: metadataFromResponse } =
              parseModelDataFromResponse(result);

            // Create main span with complete data
            const mainSpan = rootTracer.span({
              ...observationData,
              output,
              endTime: new Date(),
              usage,
              model: modelFromResponse || observationData.model,
              type: OpikSpanType.Llm,
              metadata: {
                ...observationData.metadata,
                ...metadataFromResponse,
                usage,
              },
            });

            // Check for function calls and create child spans
            const geminiResult = result as GeminiResponse;
            if (
              geminiResult.functionCalls &&
              Array.isArray(geminiResult.functionCalls)
            ) {
              geminiResult.functionCalls.forEach(
                (functionCall: GeminiFunctionCall) => {
                  mainSpan.span({
                    name: `function_call: ${functionCall.name}`,
                    startTime: new Date(),
                    endTime: new Date(),
                    input: { arguments: functionCall.args },
                    output: { function_name: functionCall.name },
                    type: OpikSpanType.Tool,
                    metadata: {
                      function_name: functionCall.name,
                      function_arguments: functionCall.args,
                    },
                  });
                }
              );
            }

            // Update trace output (will be overwritten by next call if multiple calls)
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

        return wrappedPromise as ReturnType<T>;
      }

      // 7. Handle sync response (unlikely for Gemini)
      const output = parseCompletionOutput(res);
      const usage = parseUsage(res);
      const { model: modelFromResponse, metadata: metadataFromResponse } =
        parseModelDataFromResponse(res);

      // Create main span with complete data
      const mainSpan = rootTracer.span({
        ...observationData,
        output,
        endTime: new Date(),
        usage,
        model: modelFromResponse || observationData.model,
        type: OpikSpanType.Llm,
        metadata: {
          ...observationData.metadata,
          ...metadataFromResponse,
          usage,
        },
      });

      // Check for function calls and create child spans
      const geminiRes = res as GeminiResponse;
      if (geminiRes.functionCalls && Array.isArray(geminiRes.functionCalls)) {
        geminiRes.functionCalls.forEach((functionCall: GeminiFunctionCall) => {
          mainSpan.span({
            name: `function_call: ${functionCall.name}`,
            startTime: new Date(),
            endTime: new Date(),
            input: { arguments: functionCall.args },
            output: { function_name: functionCall.name },
            type: OpikSpanType.Tool,
            metadata: {
              function_name: functionCall.name,
              function_arguments: functionCall.args,
            },
          });
        });
      }

      // Update trace output (will be overwritten by next call if multiple calls)
      if (!hasUserProvidedParent) {
        rootTracer.update({ output, endTime: new Date() });
      }

      return res as ReturnType<T>;
    } catch (error) {
      handleError(error as Error, rootTracer, observationData, {
        hasUserProvidedParent,
      });
      throw error;
    }
  };
};

/**
 * Wrap an async iterable to capture streaming responses
 * Aggregates chunks and creates span with complete data when stream ends
 */
function wrapAsyncIterable<T>(
  iterable: AsyncIterable<unknown>,
  rootTracer: OpikParent,
  hasUserProvidedParent: boolean,
  initialObservationData: ObservationData
): AsyncIterable<T> {
  async function* tracedOutputGenerator(): AsyncGenerator<
    unknown,
    void,
    unknown
  > {
    const chunks: unknown[] = [];
    let finished = false;

    try {
      // Iterate through stream
      for await (const rawChunk of iterable) {
        chunks.push(rawChunk);

        // Yield chunk to caller (pass-through)
        yield rawChunk;
      }

      finished = true;
      logStreamedSpan(
        chunks,
        rootTracer,
        hasUserProvidedParent,
        initialObservationData
      );
    } catch (error) {
      finished = true;
      handleError(error as Error, rootTracer, initialObservationData, {
        hasUserProvidedParent,
      });
      throw error;
    } finally {
      // The caller stopped reading early (`break`, or an error thrown in its
      // loop body): log the span with what was streamed so far. A failure here
      // is recorded but not thrown, so it does not replace the caller's own
      // `break` or error.
      if (!finished) {
        try {
          logStreamedSpan(
            chunks,
            rootTracer,
            hasUserProvidedParent,
            initialObservationData
          );
        } catch (error) {
          handleError(error as Error, rootTracer, initialObservationData, {
            hasUserProvidedParent,
          });
        }
      }
    }
  }

  return tracedOutputGenerator() as AsyncIterable<T>;
}

/**
 * Create the LLM span for the chunks a stream produced
 */
function logStreamedSpan(
  chunks: unknown[],
  rootTracer: OpikParent,
  hasUserProvidedParent: boolean,
  initialObservationData: ObservationData
): void {
  let usage: Record<string, number> | undefined;
  let streamedFunctionCalls: GeminiFunctionCall[] = [];
  let aggregatedOutput: Record<string, unknown> = {};
  let modelMetadata:
    | {
        model: string | undefined;
        metadata: Record<string, unknown> | undefined;
      }
    | undefined;

  // Parse usage and metadata from final chunk (Gemini includes usage_metadata in final response)
  const finalChunk = chunks[chunks.length - 1];

  if (finalChunk) {
    // The usage-only chunk may come after the chunk that carries the
    // finish reason, so read both from every chunk, not just the last.
    for (const chunk of chunks) {
      usage = parseUsage(chunk) ?? usage;
      const parsed = parseModelDataFromResponse(chunk);
      modelMetadata = {
        model: parsed.model ?? modelMetadata?.model,
        metadata: {
          ...modelMetadata?.metadata,
          ...Object.fromEntries(
            Object.entries(parsed.metadata ?? {}).filter(
              ([, value]) => value !== undefined
            )
          ),
        },
      };
    }

    const aggregated = aggregateStreamCandidates(chunks);
    streamedFunctionCalls = aggregated.functionCalls;

    if (aggregated.candidates) {
      aggregatedOutput = {
        candidates: structuredClone(aggregated.candidates),
      };
    }
  }

  // Create main span with aggregated data
  const mainSpan = rootTracer.span({
    ...initialObservationData,
    output: aggregatedOutput,
    endTime: new Date(),
    usage,
    model: modelMetadata?.model || initialObservationData.model,
    type: OpikSpanType.Llm,
    metadata: {
      ...initialObservationData.metadata,
      ...modelMetadata?.metadata,
      usage,
    },
  });

  // Create child spans for the function calls of the whole stream
  streamedFunctionCalls.forEach((functionCall: GeminiFunctionCall) => {
    mainSpan.span({
      name: `function_call: ${functionCall.name}`,
      startTime: new Date(),
      endTime: new Date(),
      input: { arguments: functionCall.args },
      output: { function_name: functionCall.name },
      type: OpikSpanType.Tool,
      metadata: {
        function_name: functionCall.name,
        function_arguments: functionCall.args,
      },
    });
  });

  // Update trace output (will be overwritten by next call if multiple calls)
  if (!hasUserProvidedParent) {
    rootTracer.update({ output: aggregatedOutput, endTime: new Date() });
  }
}

/**
 * Handle errors by creating an error span and ending the trace, unless the
 * trace or span was passed in by the caller, who then ends it.
 */
const handleError = (
  error: Error,
  rootTracer: OpikParent,
  observationData: ObservationData,
  { hasUserProvidedParent }: { hasUserProvidedParent: boolean }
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
