import React from "react";
import { Clock, Hash } from "lucide-react";
import isNumber from "lodash/isNumber";
import isUndefined from "lodash/isUndefined";

import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { CostBreakdownTarget } from "@/shared/CostBreakdown/types";
import StatChip from "@/v2/pages-shared/traces/TraceStatsDisplay/StatChip";
import CostStatChip from "@/v2/pages-shared/traces/TraceStatsDisplay/CostStatChip";
import { formatDate, formatDuration } from "@/lib/date";

type TraceStatsDisplayProps = {
  duration?: number | null;
  startTime?: string;
  endTime?: string;
  totalTokens?: number;
  estimatedCost?: number;
  costBreakdown?: CostBreakdownTarget;
};

const TraceStatsDisplay: React.FC<TraceStatsDisplayProps> = ({
  duration,
  startTime,
  endTime,
  totalTokens,
  estimatedCost,
  costBreakdown,
}) => {
  const formattedDuration = formatDuration(duration);

  const formattedStart = startTime
    ? formatDate(startTime, { includeSeconds: true })
    : "";
  const formattedEnd = endTime
    ? formatDate(endTime, { includeSeconds: true })
    : "";

  const durationTooltip = (
    <div>
      Duration in seconds: {formattedDuration}
      {formattedStart && (
        <p>
          {formattedStart}
          {formattedEnd ? ` - ${formattedEnd}` : ""}
        </p>
      )}
    </div>
  );

  return (
    <>
      {isNumber(duration) && (
        <TooltipWrapper content={durationTooltip}>
          <StatChip>
            <Clock className="size-3.5 shrink-0 text-muted-slate" />
            {formattedDuration}
          </StatChip>
        </TooltipWrapper>
      )}
      {isNumber(totalTokens) && (
        <TooltipWrapper content={`Total amount of tokens: ${totalTokens}`}>
          <StatChip>
            <Hash className="size-3.5 shrink-0 text-muted-slate" />
            {totalTokens}
          </StatChip>
        </TooltipWrapper>
      )}
      {!isUndefined(estimatedCost) && (
        <CostStatChip cost={estimatedCost} target={costBreakdown} />
      )}
    </>
  );
};

export default TraceStatsDisplay;
