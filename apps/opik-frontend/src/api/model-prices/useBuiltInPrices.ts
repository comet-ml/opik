import { useQuery } from "@tanstack/react-query";
import { QueryConfig } from "@/api/api";
import { BuiltInPrice, parseBuiltInPrices } from "@/lib/model-prices";

const BUILT_IN_PRICES_KEY = "built-in-model-prices";

const loadBuiltInPrices = async () => {
  const [liteLlm, openRouter] = await Promise.all([
    import("@/data/model_prices_and_context_window.json"),
    import("@/data/model_prices_openrouter.json"),
  ]);
  // OpenRouter's file goes last: the backend lets it replace a LiteLLM model
  // of the same name.
  return parseBuiltInPrices(liteLlm.default, openRouter.default);
};

export default function useBuiltInPrices(
  options?: QueryConfig<BuiltInPrice[]>,
) {
  return useQuery({
    queryKey: [BUILT_IN_PRICES_KEY, {}],
    queryFn: loadBuiltInPrices,
    staleTime: Infinity,
    gcTime: Infinity,
    ...options,
  });
}
