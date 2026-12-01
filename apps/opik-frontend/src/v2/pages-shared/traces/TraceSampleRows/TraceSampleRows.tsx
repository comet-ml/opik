import React from "react";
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
};

const TraceSampleRows: React.FC<TraceSampleRowsProps> = ({
  traces,
  projectId,
  isPending = false,
  pendingRows = 3,
  variant = "default",
}) => {
  const { handleRowClick, activeRowId, panels } = useTraceThreadPanelsState({
    rows: traces,
    type: "trace",
    traceDetailsPanelProps: { projectId },
  });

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
    <>
      <div className={traceSampleListVariants({ variant })}>
        {traces.map((trace) => (
          <TraceSampleRow
            key={trace.id}
            trace={trace}
            isActive={activeRowId === trace.id}
            variant={variant}
            onClick={handleRowClick}
          />
        ))}
      </div>
      {panels}
    </>
  );
};

export default TraceSampleRows;
