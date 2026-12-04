import useSpansList from "@/api/traces/useSpansList";
import { Span } from "@/types/traces";
import { COST_SPANS_STALE_TIME, costedSpansParams } from "./helpers";

type UseTraceCostSpansParams = {
  projectId: string;
  traceId: string;
  spans?: Span[];
};

export default function useTraceCostSpans({
  projectId,
  traceId,
  spans,
}: UseTraceCostSpansParams) {
  const query = useSpansList(costedSpansParams(projectId, traceId), {
    enabled: !spans && Boolean(projectId) && Boolean(traceId),
    staleTime: COST_SPANS_STALE_TIME,
  });

  if (spans) {
    return { spans, isPending: false, isError: false, isTruncated: false };
  }

  const content = query.data?.content ?? [];
  return {
    spans: content,
    isPending: query.isPending,
    isError: query.isError,
    isTruncated: (query.data?.total ?? 0) > content.length,
  };
}
