import {
  QueryFunctionContext,
  UseQueryResult,
  useQueries,
} from "@tanstack/react-query";
import { SPANS_KEY } from "@/api/api";
import {
  UseSpansListParams,
  UseSpansListResponse,
  getSpansList,
} from "@/api/traces/useSpansList";

type UseSpansListsParams<TCombined> = {
  paramsList: UseSpansListParams[];
  combine: (queries: UseQueryResult<UseSpansListResponse>[]) => TCombined;
  staleTime?: number;
};

export default function useSpansLists<TCombined>({
  paramsList,
  combine,
  staleTime,
}: UseSpansListsParams<TCombined>) {
  return useQueries({
    queries: paramsList.map((params) => ({
      queryKey: [SPANS_KEY, params],
      queryFn: (context: QueryFunctionContext) => getSpansList(context, params),
      staleTime,
    })),
    combine,
  });
}
