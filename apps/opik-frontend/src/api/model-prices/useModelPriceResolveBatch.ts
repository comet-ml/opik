import { useMemo } from "react";
import {
  QueryFunctionContext,
  hashKey,
  useQueries,
} from "@tanstack/react-query";
import chunk from "lodash/chunk";
import api, {
  MODEL_PRICE_RESOLVE_KEY,
  MODEL_PRICES_REST_ENDPOINT,
} from "@/api/api";
import {
  ModelPriceResolution,
  ModelPriceResolutions,
  ModelPriceResolveRequest,
} from "@/lib/model-prices";
import { RESOLVE_STALE_TIME } from "@/api/model-prices/useModelPriceResolve";

// The most items the backend prices in one call.
export const RESOLVE_BATCH_SIZE = 100;

const resolveBatch = async (
  { signal }: QueryFunctionContext,
  items: ModelPriceResolveRequest[],
) => {
  const { data } = await api.post<ModelPriceResolutions>(
    `${MODEL_PRICES_REST_ENDPOINT}/resolve/batch`,
    { items },
    { signal },
  );
  return data.items;
};

// Many spans share a usage, so each distinct request is asked once, which also keeps two chunks from sharing a
// query key.
const dedupe = (requests: ModelPriceResolveRequest[]) => {
  const positions = new Map<string, number>();
  const unique: ModelPriceResolveRequest[] = [];
  const answerAt = requests.map((request) => {
    const key = hashKey([request]);
    const known = positions.get(key);
    if (known !== undefined) return known;
    positions.set(key, unique.length);
    unique.push(request);
    return unique.length - 1;
  });
  return { unique, answerAt };
};

type ResolveBatchOptions = {
  enabled?: boolean;
};

// Custom rates follow each span's usage, so each span is priced with its own rather than once per model.
export default function useModelPriceResolveBatch(
  requests: ModelPriceResolveRequest[],
  { enabled = true }: ResolveBatchOptions = {},
) {
  const { unique, answerAt } = useMemo(() => dedupe(requests), [requests]);
  const chunks = chunk(unique, RESOLVE_BATCH_SIZE);
  return useQueries({
    queries: chunks.map((items) => ({
      // Under the resolve key, so a saved price list refetches these with the single resolves.
      queryKey: [MODEL_PRICE_RESOLVE_KEY, "batch", items],
      queryFn: (context: QueryFunctionContext) => resolveBatch(context, items),
      staleTime: RESOLVE_STALE_TIME,
      enabled: enabled && items.length > 0,
    })),
    combine: (results) => {
      const isError = results.some((result) => result.isError);
      // As with a single resolve, an old cached answer is held back until the refetch confirms or replaces it.
      const isPending = results.some(
        (result) => result.isPending || (result.isFetching && result.isStale),
      );
      if (isError || isPending) return { data: undefined, isPending, isError };
      const answers = results.flatMap(
        (result) => result.data ?? ([] as ModelPriceResolution[]),
      );
      return {
        data: answerAt.map((position) => answers[position]),
        isPending,
        isError,
      };
    },
  });
}
