import React from "react";
import { Span } from "@/types/traces";
import ModelCostBreakdown from "./ModelCostBreakdown";
import useTraceCostSpans from "./useTraceCostSpans";
import { COSTED_SPANS_LIMIT } from "./helpers";
import { formatTokens } from "./format";
import NoPriceNote from "./NoPriceNote";
import { unpricedSpansOf } from "./unpriced";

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
  const unpricedSpans = unpricedSpansOf(spans);

  return (
    <>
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
      {unpricedSpans.length > 0 && (
        <div className="border-t px-4 py-3" data-testid="trace-cost-unpriced">
          {/* The card's footer already links to the Cost center. */}
          <NoPriceNote
            spans={unpricedSpans}
            scope="trace"
            showsCostCenterLink={false}
          />
        </div>
      )}
    </>
  );
};

export default TraceCostBreakdown;
