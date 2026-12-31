import { withTracing } from "./decorators";
import { OpikSingleton } from "./singleton";
import { OpikExtension, TrackOpikConfig } from "./types";

export const trackOpenAI = <SDKType extends object>(
  sdk: SDKType,
  opikConfig?: TrackOpikConfig
): SDKType & OpikExtension => {
  return new Proxy(sdk, {
    get(wrappedSdk, propKey, proxy) {
      const originalProperty = wrappedSdk[propKey as keyof SDKType];

      const generationName =
        opikConfig?.generationName ??
        `${sdk.constructor?.name || "OpenAI"}.${propKey.toString()}`;

      const config = {
        ...opikConfig,
        generationName,
        client: opikConfig?.client ?? OpikSingleton.getInstance(),
      };

      if (propKey === "flush") {
        return config.client.flush.bind(config.client);
      }

      // withOptions() returns a new client, not a model call: track that client
      // instead of logging the call itself.
      if (propKey === "withOptions" && typeof originalProperty === "function") {
        return (...args: unknown[]) =>
          trackOpenAI(originalProperty.apply(wrappedSdk, args), opikConfig);
      }

      if (typeof originalProperty === "function") {
        const method = originalProperty.bind(wrappedSdk);
        // A list returns a page promise, not a stream of model output.
        if (propKey === "list") {
          return method;
        }

        const traced = withTracing(method, config);
        return (...args: unknown[]) => {
          // Resource calls can take no arguments or start with an ID.
          if (args[0] === null || typeof args[0] !== "object") {
            return method(...args);
          }
          return traced(...args);
        };
      }

      const isNestedOpenAIObject =
        originalProperty &&
        !Array.isArray(originalProperty) &&
        !(originalProperty instanceof Date) &&
        typeof originalProperty === "object";

      if (isNestedOpenAIObject) {
        return trackOpenAI(originalProperty, config);
      }

      return Reflect.get(wrappedSdk, propKey, proxy);
    },
  }) as SDKType & OpikExtension;
};
