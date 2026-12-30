import React from "react";
import { Coins, Hash, ListTree, Timer } from "lucide-react";
import { Trace } from "@/types/traces";
import { PROVIDERS } from "@/constants/providers";
import { formatDate, formatDuration } from "@/lib/date";
import { formatCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { Skeleton } from "@/ui/skeleton";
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
  summary?: string;
  isSummaryLoading?: boolean;
};

const TraceSampleRow: React.FC<TraceSampleRowProps> = ({
  trace,
  isActive,
  onClick,
  variant,
  summary,
  isSummaryLoading = false,
}) => {
  const isCompact = variant === "compact";
  const text = isCompact ? (getTraceRequestText(trace) ?? summary) : undefined;
  const cellClassName = traceSampleCellVariants({ variant });
  const provider = trace.providers?.[0];
  const providerConfig = provider ? PROVIDERS[provider] : undefined;

  const renderLead = () => {
    if (text) {
      return (
        <TooltipWrapper content={text} nonInteractive>
          <span className="block truncate">{text}</span>
        </TooltipWrapper>
      );
    }
    if (isCompact && isSummaryLoading) {
      return <Skeleton className="h-3 w-40 max-w-full" />;
    }
    return (
      <span>
        {trace.id.slice(0, 4)}...{trace.id.slice(-3)}
      </span>
    );
  };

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
        {renderLead()}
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
