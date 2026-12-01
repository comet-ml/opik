import React from "react";
import { Coins, Hash, ListTree, Timer } from "lucide-react";
import { Trace } from "@/types/traces";
import { PROVIDERS } from "@/constants/providers";
import { formatDate, formatDuration } from "@/lib/date";
import { formatCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import TraceSampleRowCell from "@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRowCell";

type TraceSampleRowProps = {
  trace: Trace;
  isActive: boolean;
  onClick: (trace: Trace) => void;
};

const TraceSampleRow: React.FC<TraceSampleRowProps> = ({
  trace,
  isActive,
  onClick,
}) => {
  const provider = trace.providers?.[0];
  const providerConfig = provider ? PROVIDERS[provider] : undefined;

  return (
    <button
      type="button"
      onClick={() => onClick(trace)}
      className={cn(
        "comet-body-xs flex w-full items-center gap-4 rounded-md border border-border px-3 py-2 text-left transition-colors hover:border-primary hover:bg-muted/50",
        isActive && "border-primary bg-primary-100",
      )}
    >
      <TraceSampleRowCell
        icon={ListTree}
        iconClassName="text-[var(--chart-violet)]"
        className="comet-body-xs-accented"
      >
        {trace.id.slice(0, 4)}...{trace.id.slice(-3)}
      </TraceSampleRowCell>
      <TraceSampleRowCell icon={Timer}>
        {formatDuration(trace.duration)}
      </TraceSampleRowCell>
      <TraceSampleRowCell icon={Hash}>
        {(trace.span_count ?? 0).toLocaleString()}
      </TraceSampleRowCell>
      <TraceSampleRowCell icon={Coins}>
        {formatCost(trace.total_estimated_cost)}
      </TraceSampleRowCell>
      {providerConfig?.icon && (
        <TraceSampleRowCell icon={providerConfig.icon}>
          {providerConfig.label}
        </TraceSampleRowCell>
      )}
      <span className="ml-auto whitespace-nowrap text-muted-slate">
        {formatDate(trace.last_updated_at)}
      </span>
    </button>
  );
};

export default TraceSampleRow;
