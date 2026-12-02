import React from "react";
import { Trace } from "@/types/traces";
import useTraceThreadPanelsState from "@/v2/pages-shared/traces/useTraceThreadPanelsState";
import { Skeleton } from "@/ui/skeleton";
import TraceSampleRow from "@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRow";

type TraceSampleRowsProps = {
  traces: Trace[];
  projectId: string;
  isPending?: boolean;
  pendingRows?: number;
};

const TraceSampleRows: React.FC<TraceSampleRowsProps> = ({
  traces,
  projectId,
  isPending = false,
  pendingRows = 3,
}) => {
  const { handleRowClick, activeRowId, panels } = useTraceThreadPanelsState({
    rows: traces,
    type: "trace",
    traceDetailsPanelProps: { projectId },
  });

  if (isPending) {
    return (
      <div className="flex flex-col gap-1.5">
        {Array.from({ length: pendingRows }, (_, i) => (
          <Skeleton key={i} className="h-9 w-full rounded-md" />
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
      <div className="flex flex-col gap-1.5">
        {traces.map((trace) => (
          <TraceSampleRow
            key={trace.id}
            trace={trace}
            isActive={activeRowId === trace.id}
            onClick={handleRowClick}
          />
        ))}
      </div>
      {panels}
    </>
  );
};

export default TraceSampleRows;
