import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, {
  MODEL_PRICE_CATALOG_KEY,
  MODEL_PRICES_REST_ENDPOINT,
  QueryConfig,
} from "@/api/api";
import { ModelPriceCatalog } from "@/lib/model-prices";

const getModelPriceCatalog = async ({ signal }: QueryFunctionContext) => {
  const { data } = await api.get<ModelPriceCatalog>(
    `${MODEL_PRICES_REST_ENDPOINT}/catalog`,
    { signal },
  );
  return data;
};

export default function useModelPriceCatalog(
  options?: QueryConfig<ModelPriceCatalog>,
) {
  return useQuery({
    queryKey: [MODEL_PRICE_CATALOG_KEY, {}],
    queryFn: (context) => getModelPriceCatalog(context),
    ...options,
  });
}
