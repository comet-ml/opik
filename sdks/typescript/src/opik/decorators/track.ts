/* eslint-disable @typescript-eslint/no-explicit-any */
import { OpikClient } from "@/client/Client";
import { isTracingActive } from "@/config/TracingRuntimeConfig";
import { logger } from "@/utils/logger";
import { SpanType } from "@/rest_api/api/types/SpanType";
import { isPlainObject } from "@/rest_api/core/schemas/utils/isPlainObject";
import { Span } from "@/tracer/Span";
import { Trace } from "@/tracer/Trace";
import { AsyncLocalStorage } from "node:async_hooks";
import { getPresetTraceId } from "@/runner/context";
import { register, extractParams, type Param } from "@/runner/registry";
import { activateRunner } from "@/runner/activate";

type TrackContext =
  | {
      span?: Span;
      trace?: Trace;
    }
  | { span: Span; trace: Trace };

const DEFAULT_TRACK_NAME = "track.decorator";

export const trackStorage = new AsyncLocalStorage<TrackContext>();

export const getTrackContext = (): Required<TrackContext> | undefined => {
  const { span, trace } = trackStorage.getStore() || {};

  if (!span || !trace) {
    return undefined;
  }

  return { span, trace };
};

function isPromise(obj: any): obj is Promise<any> {
  return (
    !!obj &&
    (typeof obj === "object" || typeof obj === "function") &&
    typeof obj.then === "function"
  );
}

// The prototypes every real generator object inherits from. Checking the prototype
// chain (rather than `Symbol.toStringTag`, which any object can set) means only objects
// created by `function*` / `async function*` are traced as streams.
const GeneratorPrototype = Object.getPrototypeOf(
  Object.getPrototypeOf((function* () {})())
);
const AsyncGeneratorPrototype = Object.getPrototypeOf(
  Object.getPrototypeOf((async function* () {})())
);

/**
 * Only real generator objects are traced as streams. Other iterables a tracked function
 * may return — arrays, Maps, a ReadableStream, an SDK stream object with its own methods
 * (`tee()`, `controller`, `getReader()`) — are returned unchanged, because wrapping them
 * would hide those methods from the caller.
 */
function hasPrototype(obj: unknown, proto: object): boolean {
  try {
    return typeof obj === "object" && obj !== null && Object.prototype.isPrototypeOf.call(proto, obj);
  } catch {
    // A Proxy whose getPrototypeOf trap throws is not a generator.
    return false;
  }
}

function isAsyncGenerator(obj: unknown): obj is AsyncGenerator<any> {
  return hasPrototype(obj, AsyncGeneratorPrototype);
}

function isGenerator(obj: unknown): obj is Generator<any> {
  return hasPrototype(obj, GeneratorPrototype);
}

type StreamHooks = {
  span: Span;
  trace?: Trace;
  enrichSpan?: (result: any) => Record<string, unknown>;
  runInContext: <R>(fn: () => R) => R;
};

/**
 * State shared by the sync and async generator wrappers. Every step of the wrapped
 * generator (`next`, `return`, `throw`) reports its outcome here, so the span is closed
 * exactly once: on success when the generator finishes (including an early `return`
 * after its cleanup has run), or on the first error that escapes it.
 */
function makeStreamTracker(hooks: StreamHooks) {
  const chunks: any[] = [];
  let settled = false;

  const fail = (error: unknown) => {
    if (settled) return;
    settled = true;
    logError({ span: hooks.span, error, trace: hooks.trace });
  };

  const succeed = () => {
    if (settled) return;
    settled = true;
    try {
      logSuccess({
        span: hooks.span,
        result: chunks,
        trace: hooks.trace,
        enrichSpan: hooks.enrichSpan,
      });
    } catch (error) {
      // The generator itself succeeded, so a tracing failure such as a throwing
      // `enrichSpan` must not reject the caller's final `next()`/`return()`.
      // Close the span without the enrichment and log the problem instead.
      logger.warn(
        "enrichSpan failed for a tracked generator; the span is logged without it:",
        error instanceof Error ? error.message : error
      );
      try {
        logSuccess({ span: hooks.span, result: chunks, trace: hooks.trace });
      } catch (finalizeError) {
        logger.warn("Failed to finalize the span of a tracked generator:", finalizeError);
      }
    }
  };

  return {
    record(result: IteratorResult<any>): IteratorResult<any> {
      if (result.done) {
        succeed();
      } else {
        chunks.push(result.value);
      }
      return result;
    },
    fail,
  };
}

/**
 * Wraps a generator returned by a tracked function so the span stays open for the whole
 * stream: yielded values become the output, the span closes when the generator finishes
 * or the caller stops early, and an error that escapes the generator is recorded and
 * re-thrown. A generator that catches an error injected with `throw()` and keeps going
 * is not recorded as failed.
 *
 * Each step runs the generator through `runInContext`, so the generator's span stays the
 * current one while its body runs — including `finally` blocks run by an early `return()`
 * — and nested tracked calls attach to it as children.
 */
function traceAsyncGenerator(
  source: AsyncGenerator<any>,
  hooks: StreamHooks
): AsyncGenerator<any> {
  const tracker = makeStreamTracker(hooks);
  const step = async (
    advance: () => Promise<IteratorResult<any>>
  ): Promise<IteratorResult<any>> => {
    let result: IteratorResult<any>;
    try {
      result = await hooks.runInContext(advance);
    } catch (error) {
      tracker.fail(error);
      throw error;
    }
    return tracker.record(result);
  };

  // The wrapper is its own iterator, like a real generator, so both `for await` and
  // direct `gen.next()` / `gen.return()` / `gen.throw()` calls keep working.
  const wrapped = {
    next: (...args: [] | [any]) => step(() => source.next(...args)),
    return: (value?: any) => step(() => source.return(value)),
    throw: (error?: any) => step(() => source.throw(error)),
    [Symbol.asyncIterator]() {
      return wrapped;
    },
  };
  return wrapped as unknown as AsyncGenerator<any>;
}

/**
 * Sync-generator counterpart of {@link traceAsyncGenerator}.
 */
function traceGenerator(
  source: Generator<any>,
  hooks: StreamHooks
): Generator<any> {
  const tracker = makeStreamTracker(hooks);
  const step = (advance: () => IteratorResult<any>): IteratorResult<any> => {
    let result: IteratorResult<any>;
    try {
      result = hooks.runInContext(advance);
    } catch (error) {
      tracker.fail(error);
      throw error;
    }
    return tracker.record(result);
  };

  const wrapped = {
    next: (...args: [] | [any]) => step(() => source.next(...args)),
    return: (value?: any) => step(() => source.return(value)),
    throw: (error?: any) => step(() => source.throw(error)),
    [Symbol.iterator]() {
      return wrapped;
    },
  };
  return wrapped as unknown as Generator<any>;
}

function logSpan({
  name,
  parentSpan,
  projectName,
  trace,
  type = "llm",
  environment,
}: {
  name: string;
  parentSpan?: Span;
  projectName?: string;
  trace?: Trace;
  type?: SpanType;
  environment?: string;
}) {
  logger.debug("Creating new span:", {
    name,
    parentSpan: parentSpan?.data.id,
    projectName,
    type,
    environment,
  });
  let spanTrace = trace;

  if (!spanTrace) {
    const presetTraceId = getPresetTraceId();
    spanTrace = getTrackOpikClient().trace({
      name,
      projectName,
      ...(environment !== undefined ? { environment } : {}),
      ...(presetTraceId ? { id: presetTraceId } : {}),
    });
  } else if (
    environment !== undefined &&
    environment !== spanTrace.data.environment
  ) {
    logger.warn(
      `Nested @track requested environment "${environment}", but the enclosing trace already uses "${spanTrace.data.environment ?? "(none)"}". The outer environment will be used.`
    );
  }

  const span = spanTrace.span({
    name,
    parentSpanId: parentSpan?.data.id,
    projectName,
    type,
  });

  logger.debug("Span created with ID:", span.data.id);
  return { span, trace: spanTrace };
}

function logStart({
  args,
  span,
  trace,
}: {
  args: any[];
  span: Span;
  trace?: Trace;
}) {
  logger.debug("Starting span execution:", {
    spanId: span.data.id,
    traceId: trace?.data.id,
  });
  if (args.length === 0) {
    return;
  }

  const input = { arguments: args };
  logger.debug("Recording span input");
  span.update({ input });

  if (trace) {
    logger.debug("Recording trace input");
    trace.update({ input });
  }
}

function logSuccess({
  result,
  span,
  trace,
  enrichSpan,
}: {
  result: any;
  span: Span;
  trace?: Trace;
  enrichSpan?: (result: any) => Record<string, unknown>;
}) {
  logger.debug("Recording successful execution:", {
    spanId: span.data.id,
    traceId: trace?.data.id,
  });
  // Keep only what the output schema accepts as is; wrap anything else (a string, a list of
  // strings, a Date, a class instance) so one call cannot fail the whole batch at flush.
  const output =
    result === null ||
    isPlainObject(result) ||
    (Array.isArray(result) && result.every(isPlainObject))
      ? result
      : { result };
  const endTime = new Date();

  // Build the update object with standard fields
  const spanUpdate: Record<string, unknown> = { endTime, output };

  // Enrich the span with additional data if enrichSpan function is provided
  if (enrichSpan) {
    const enrichedData = enrichSpan(result);
    Object.assign(spanUpdate, enrichedData);
  }

  // Output set through getTrackContext() during the call is final: the return value doesn't
  // replace it (the same rule as the Python SDK).
  spanUpdate.output = span.data.output ?? spanUpdate.output;
  span.update(spanUpdate);

  if (trace) {
    trace.update({ endTime, output: trace.data.output ?? output });
  }
}

/**
 * Turns whatever was thrown into the `ErrorInfo` the span and trace report. Nothing in here may
 * propagate: this runs inside `executeTrack`'s catch, so an exception would replace the caller's
 * own failure and skip both `end()` calls. Reading `message`/`name`/`stack` off a non-`Error` does
 * that for `null`/`undefined`, and `String()` itself throws for a value that cannot be converted
 * to a primitive (`Object.create(null)`) or whose `toString` throws.
 */
function toErrorInfo(error: unknown): {
  message: string;
  exceptionType: string;
  traceback: string;
} {
  try {
    const err = error instanceof Error ? error : new Error(String(error));
    return {
      message: err.message,
      exceptionType: err.name,
      // A coerced non-Error has no stack of its own, and the one `new Error()` would
      // capture here points at this decorator rather than at the caller's code.
      traceback: error instanceof Error ? (err.stack ?? "") : "",
    };
  } catch {
    return {
      message: "<thrown value could not be described>",
      exceptionType: "Error",
      traceback: "",
    };
  }
}

function logError({
  span,
  error,
  trace,
}: {
  span: Span;
  error: any;
  trace?: Trace;
}) {
  const errorInfo = toErrorInfo(error);

  logger.error("Recording execution error:", {
    spanId: span.data.id,
    traceId: trace?.data.id,
    // `errorInfo` is what the backend receives; the log line keeps its pre-existing
    // { name, message, stack } shape so log consumers that match those keys still work.
    error:
      error instanceof Error
        ? {
            name: errorInfo.exceptionType,
            message: errorInfo.message,
            stack: errorInfo.traceback,
          }
        : error,
  });

  span.update({ errorInfo });
  span.end();

  if (trace) {
    trace.update({ errorInfo });
    trace.end();
  }
}

function executeTrack<T extends (...args: any[]) => any>(
  {
    name,
    projectName,
    type,
    enrichSpan,
    environment,
  }: {
    name?: string;
    projectName?: string;
    type?: SpanType;
    enrichSpan?: (result: any) => Record<string, unknown>;
    environment?: string;
  } = {},
  originalFn: T
): T {
  const wrappedFn = function (this: any, ...args: any[]): ReturnType<T> {
    if (!isTracingActive()) {
      return originalFn.apply(this, args);
    }

    const context = trackStorage.getStore();
    const { span, trace } = logSpan({
      name: name ?? (originalFn.name || DEFAULT_TRACK_NAME),
      parentSpan: context?.span,
      projectName,
      trace: context?.trace,
      type,
      environment,
    });
    const isRootSpan = !context;
    const fnThis = this as any;

    return trackStorage.run({ span, trace }, () => {
      const currentTrace = isRootSpan ? trace : undefined;
      try {
        logStart({ args, span, trace: currentTrace });

        const result = originalFn.apply(fnThis, args);

        if (isPromise(result)) {
          return result.then(
            (res: any) => {
              logSuccess({
                span,
                result: res,
                trace: currentTrace,
                enrichSpan,
              });
              return res;
            },
            (err) => {
              logError({
                span,
                error: err,
                trace: currentTrace,
              });

              throw err;
            }
          ) as ReturnType<T>;
        }

        // Generators: keep the span open until the caller finishes
        // consuming them, instead of closing it now with an empty `{}` output.
        if (isAsyncGenerator(result) || isGenerator(result)) {
          const hooks: StreamHooks = {
            span,
            trace: currentTrace,
            enrichSpan,
            runInContext: (fn) => trackStorage.run({ span, trace }, fn),
          };
          return (
            isAsyncGenerator(result)
              ? traceAsyncGenerator(result, hooks)
              : traceGenerator(result, hooks)
          ) as ReturnType<T>;
        }

        logSuccess({
          span,
          result,
          trace: currentTrace,
          enrichSpan,
        });

        return result;
      } catch (error) {
        logError({
          span,
          error,
          trace: currentTrace,
        });
        throw error;
      }
    });
  };

  return wrappedFn as T;
}

type TrackOptions = {
  name?: string;
  projectName?: string;
  type?: SpanType;
  /**
   * Environment to tag the trace with. When the root @track creates the
   * trace, the value is persisted on the trace and inherited by all child
   * spans. Per-call values on nested @track calls are ignored — the
   * trace's environment always wins.
   */
  environment?: string;
  /**
   * Optional function to enrich the span with additional data extracted from the result.
   * Called before the span is finalized with the success result.
   *
   * @param result - The return value from the tracked function
   * @returns An object with fields to merge into the span (usage, model, provider, metadata, etc.)
   */
  enrichSpan?: (result: any) => Record<string, unknown>;
  /**
   * When true, registers this function as a runner entrypoint.
   * The function will be available for remote execution via the Opik runner.
   * Only effective when used with the function wrapper syntax: track({ entrypoint: true }, fn)
   */
  entrypoint?: boolean;
  /**
   * Explicit parameter descriptors for the entrypoint function.
   * Use this when the SDK is bundled/minified (parameter names are mangled at build time).
   * If omitted, parameter names are extracted from the function source at runtime.
   */
  params?: Param[];
};

type OriginalFunction = (...args: any[]) => any;

export function track(
  optionsOrOriginalFunction: TrackOptions | OriginalFunction,
  originalFunction?: OriginalFunction
) {
  if (typeof optionsOrOriginalFunction === "function") {
    return executeTrack({}, optionsOrOriginalFunction);
  }

  const options = optionsOrOriginalFunction;

  if (originalFunction) {
    const wrapped = executeTrack(options, originalFunction);
    if (options.entrypoint) {
      applyEntrypoint(originalFunction, wrapped, options);
    }
    return wrapped;
  }

  return function (...args: any[]): any {
    // New decorator API: (value, context)
    if (
      args.length === 2 &&
      typeof args[1] === "object" &&
      args[1] !== null &&
      "kind" in args[1]
    ) {
      const [originalMethod, context] = args as [
        (...args: any[]) => any,
        { kind: string; name: string | symbol },
      ];

      if (context.kind !== "method") {
        throw new Error("track decorator is only applicable to methods");
      }

      return executeTrack(options, originalMethod);
    }

    // Legacy decorator API: (target, propertyKey, descriptor)
    const [, , descriptor] = args as [
      object,
      string | symbol,
      PropertyDescriptor,
    ];

    if (!descriptor || typeof descriptor.value !== "function") {
      throw new Error("track decorator can only be applied to methods");
    }

    const originalMethod = descriptor.value;
    descriptor.value = executeTrack(options, originalMethod);
    return descriptor;
  };
}

function applyEntrypoint(
  originalFn: OriginalFunction,
  wrappedFn: OriginalFunction,
  options: TrackOptions
): void {
  const agentName = options.name || originalFn.name;
  if (!agentName) {
    throw new Error(
      "entrypoint functions must have a name. Provide one via track({ name: '...' }) or use a named function."
    );
  }
  const agentProject =
    options.projectName || getTrackOpikClient().config.projectName;
  const rawParams = options.params ?? extractParams(originalFn);

  const supportedTypes = new Set(["string", "number", "float", "integer", "boolean"]);
  const unsupported = rawParams.filter((p) => !supportedTypes.has(p.type));
  if (unsupported.length > 0) {
    const names = unsupported.map((p) => `${p.name} (${p.type})`);
    logger.warn(
      `Could not resolve type for parameter(s) [${names.join(", ")}] in "${agentName}". ` +
        `These parameters will default to 'string' and cannot be modified via the UI. ` +
        `Consider using a supported type (string, number, boolean) or choosing a different entrypoint.`
    );
  }

  const params = rawParams.map((p) => ({
    ...p,
    type: p.type === "number" ? "float" : p.type,
  }));

  register({
    func: wrappedFn,
    name: agentName,
    project: agentProject,
    params,
    docstring: "",
  });

  activateRunner();
}

let _cachedTrackOpikClient: OpikClient | null = null;

export function getTrackOpikClient(): OpikClient {
  if (_cachedTrackOpikClient === null) {
    _cachedTrackOpikClient = new OpikClient();
  }
  return _cachedTrackOpikClient;
}

export function _resetTrackOpikClientCache(): void {
  _cachedTrackOpikClient = null;
}
