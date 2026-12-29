import { useMutation, useQueryClient } from "@tanstack/react-query";
import { AxiosError } from "axios";
import api, {
  MODEL_PRICE_CATALOG_KEY,
  MODEL_PRICE_HISTORY_KEY,
  MODEL_PRICE_RESOLVE_KEY,
  MODEL_PRICES_REST_ENDPOINT,
} from "@/api/api";
import { ModelPriceReplace, ModelPriceReplaceResult } from "@/lib/model-prices";

type UseModelPricesReplaceMutationParams = {
  request: ModelPriceReplace;
  dryRun: boolean;
};

const useModelPricesReplaceMutation = () => {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async ({
      request,
      dryRun,
    }: UseModelPricesReplaceMutationParams) => {
      const { data } = await api.put<ModelPriceReplaceResult>(
        MODEL_PRICES_REST_ENDPOINT,
        request,
        { params: { dry_run: dryRun } },
      );
      return data;
    },
    onSuccess: (result) => {
      if (!result.saved) return;
      const reloaded = queryClient.invalidateQueries({
        queryKey: [MODEL_PRICE_CATALOG_KEY],
      });
      queryClient.invalidateQueries({ queryKey: [MODEL_PRICE_HISTORY_KEY] });
      queryClient.invalidateQueries({ queryKey: [MODEL_PRICE_RESOLVE_KEY] });
      // Returned, so the save stays pending until the catalog is reloaded: a save started before then would send the
      // old version and be refused as a conflict. The response has the new version but not the rows, and a fresh
      // version on the old rows would undo this save.
      return reloaded;
    },
    onError: (error) => {
      if ((error as AxiosError).response?.status !== 409) return;
      queryClient.invalidateQueries({ queryKey: [MODEL_PRICE_HISTORY_KEY] });
    },
  });
};

export default useModelPricesReplaceMutation;
