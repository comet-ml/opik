import {
  ModelPriceResolveRequest,
  billedListVersionOf,
  parseCostVersion,
} from "@/lib/model-prices";
import useModelPriceResolve from "@/api/model-prices/useModelPriceResolve";

type BilledPriceResolveOptions = {
  enabled?: boolean;
};

// Today's prices, and the ones the spans were billed with: the organization's list at their stamped version, or the
// built-in prices alone.
export default function useBilledPriceResolve(
  request: ModelPriceResolveRequest,
  costVersion: string | null | undefined,
  { enabled = true }: BilledPriceResolveOptions = {},
) {
  const listVersion = billedListVersionOf(parseCostVersion(costVersion));
  const isBilledEnabled = enabled && listVersion !== undefined;
  const today = useModelPriceResolve(request, { enabled });
  const billed = useModelPriceResolve(
    { ...request, list_version: listVersion },
    { enabled: isBilledEnabled },
  );
  // Without the billed prices the card still explains the cost with today's.
  const isBilledPending =
    isBilledEnabled &&
    !billed.isError &&
    (billed.isPending || billed.isRevalidating);

  return {
    data: today.data,
    billed: isBilledEnabled && !billed.isError ? billed.data : undefined,
    isPending: today.isPending || isBilledPending,
    isRevalidating: today.isRevalidating,
    isError: today.isError,
  };
}
