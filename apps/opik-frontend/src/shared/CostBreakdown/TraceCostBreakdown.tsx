import React from "react";
import { Span } from "@/types/traces";
import ModelCostBreakdown from "./ModelCostBreakdown";
import useTraceCostSpans from "./useTraceCostSpans";
import { COSTED_SPANS_LIMIT } from "./helpers";
import { formatTokens } from "./format";

type TraceCostBreakdownProps = {
  projectId: string;
  traceId: string;
  cost?: number;
  spans?: Span[];
};

const TraceCostBreakdown: React.FC<TraceCostBreakdownProps> = ({
  projectId,
  traceId,
  cost,
  spans,
}) => {
  const result = useTraceCostSpans({ projectId, traceId, spans });

  return (
    <ModelCostBreakdown
      spans={result.spans}
      total={cost ?? 0}
      entity="trace"
      isPending={result.isPending}
      isError={result.isError}
      scopeNote={
        result.isTruncated
          ? `Based on the first ${formatTokens(
              COSTED_SPANS_LIMIT,
            )} spans with a cost.`
          : undefined
      }
    />
  );
};

export default TraceCostBreakdown;
