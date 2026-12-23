import React from "react";
import { Trace } from "@/types/traces";
import useTracesByIds from "@/api/traces/useTracesByIds";
import TraceSampleRows from "@/v2/pages-shared/traces/TraceSampleRows/TraceSampleRows";

// It's only a sample — cap the parallel trace fetches.
const SAMPLE_LIMIT = 5;

type AffectedTracesSampleProps = {
  projectId: string;
  // Deduped trace ids exhibiting the issue; empty when none resolved.
  traceIds: string[];
};

const AffectedTracesSample: React.FC<AffectedTracesSampleProps> = ({
  projectId,
  traceIds,
}) => {
  const sampleIds = traceIds.slice(0, SAMPLE_LIMIT);
  const results = useTracesByIds({
    traceIds: sampleIds,
    stripAttachments: true,
  });

  const isPending = sampleIds.length > 0 && results.some((r) => r.isPending);
  // Drop ids that no longer resolve (e.g. a deleted trace) rather than erroring.
  const traces = results
    .map((r) => r.data)
    .filter((t): t is Trace => Boolean(t));

  return (
    <TraceSampleRows
      traces={traces}
      projectId={projectId}
      isPending={isPending}
      pendingRows={Math.min(sampleIds.length, 4)}
    />
  );
};

export default AffectedTracesSample;
