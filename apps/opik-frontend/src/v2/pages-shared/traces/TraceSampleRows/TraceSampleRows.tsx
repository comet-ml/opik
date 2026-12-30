import React from "react";
import { TraceSummary } from "@/types/topics";
import { Trace } from "@/types/traces";
import useTraceThreadPanelsState from "@/v2/pages-shared/traces/useTraceThreadPanelsState";
import { Skeleton } from "@/ui/skeleton";
import TraceSampleRow from "@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRow";
import {
  TraceSampleRowsVariant,
  traceSampleListVariants,
  traceSampleSkeletonVariants,
} from "@/v2/pages-shared/traces/TraceSampleRows/styles";

type TraceSampleRowsProps = {
  traces: Trace[];
  projectId: string;
  isPending?: boolean;
  pendingRows?: number;
  variant?: TraceSampleRowsVariant;
  // Compact rows only: what a row shows when its trace has no readable request.
  summaries?: TraceSummary[];
  isSummariesLoading?: boolean;
  onRowOpen?: (trace: Trace) => void;
};

const TraceSampleRows: React.FC<TraceSampleRowsProps> = ({
  traces,
  projectId,
  isPending = false,
  pendingRows = 3,
  variant = "default",
  summaries,
  isSummariesLoading = false,
  onRowOpen,
}) => {
  const { handleRowClick, activeRowId, panels } = useTraceThreadPanelsState({
    rows: traces,
    type: "trace",
    traceDetailsPanelProps: { projectId },
  });

  const renderRows = () => {
    if (isPending) {
      return (
        <div className={traceSampleListVariants({ variant })}>
          {Array.from({ length: pendingRows }, (_, i) => (
            <Skeleton
              key={i}
              className={traceSampleSkeletonVariants({ variant })}
            />
          ))}
        </div>
      );
    }
    if (!traces.length) {
      return (
        <p className="comet-body-xs text-muted-slate">No traces to show yet.</p>
      );
    }
    return (
      <div className={traceSampleListVariants({ variant })}>
        {traces.map((trace) => (
          <TraceSampleRow
            key={trace.id}
            trace={trace}
            isActive={activeRowId === trace.id}
            variant={variant}
            summary={
              summaries?.find(({ trace_id }) => trace_id === trace.id)?.summary
            }
            isSummaryLoading={isSummariesLoading}
            onClick={(row) => {
              // A click on the open row closes it.
              if (activeRowId !== row.id) onRowOpen?.(row);
              handleRowClick(row);
            }}
          />
        ))}
      </div>
    );
  };

  // The panels follow the `trace` URL param, not the rows: a trace opened from a link must still show and close while
  // the samples load, fail or come back empty.
  return (
    <>
      {renderRows()}
      {panels}
    </>
  );
};

export default TraceSampleRows;
