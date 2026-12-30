import React from "react";
import { Coins, Hash, ListTree, Timer } from "lucide-react";
import { Trace } from "@/types/traces";
import { PROVIDERS } from "@/constants/providers";
import { formatDate, formatDuration } from "@/lib/date";
import { formatCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import TraceSampleRowCell from "@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRowCell";
import { getTraceRequestText } from "@/v2/pages-shared/traces/TraceSampleRows/helpers";
import {
  TraceSampleRowsVariant,
  traceSampleCellVariants,
  traceSampleIdIconVariants,
  traceSampleIdVariants,
  traceSampleRowVariants,
} from "@/v2/pages-shared/traces/TraceSampleRows/styles";

type TraceSampleRowProps = {
  trace: Trace;
  isActive: boolean;
  onClick: (trace: Trace) => void;
  variant: TraceSampleRowsVariant;
};

const TraceSampleRow: React.FC<TraceSampleRowProps> = ({
  trace,
  isActive,
  onClick,
  variant,
}) => {
  const isCompact = variant === "compact";
  const requestText = isCompact ? getTraceRequestText(trace) : undefined;
  const cellClassName = traceSampleCellVariants({ variant });
  const provider = trace.providers?.[0];
  const providerConfig = provider ? PROVIDERS[provider] : undefined;

  return (
    <button
      type="button"
      onClick={() => onClick(trace)}
      className={cn(
        traceSampleRowVariants({ variant }),
        isActive && "border-primary bg-primary-100",
      )}
    >
      <TraceSampleRowCell
        icon={ListTree}
        iconClassName={traceSampleIdIconVariants({ variant })}
        className={traceSampleIdVariants({ variant })}
      >
        {requestText ? (
          <TooltipWrapper content={requestText} nonInteractive>
            <span className="block truncate">{requestText}</span>
          </TooltipWrapper>
        ) : (
          <span>
            {trace.id.slice(0, 4)}...{trace.id.slice(-3)}
          </span>
        )}
      </TraceSampleRowCell>
      <TraceSampleRowCell icon={Timer} className={cellClassName}>
        {formatDuration(trace.duration)}
      </TraceSampleRowCell>
      {!isCompact && (
        <TraceSampleRowCell icon={Hash} className={cellClassName}>
          {(trace.span_count ?? 0).toLocaleString()}
        </TraceSampleRowCell>
      )}
      <TraceSampleRowCell icon={Coins} className={cellClassName}>
        {formatCost(trace.total_estimated_cost)}
      </TraceSampleRowCell>
      {!isCompact && (
        <>
          {providerConfig?.icon && (
            <TraceSampleRowCell icon={providerConfig.icon}>
              {providerConfig.label}
            </TraceSampleRowCell>
          )}
          <span className="ml-auto whitespace-nowrap text-muted-slate">
            {formatDate(trace.last_updated_at)}
          </span>
        </>
      )}
    </button>
  );
};

export default TraceSampleRow;
