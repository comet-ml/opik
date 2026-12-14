import React from "react";
import ModelCostBreakdown from "./ModelCostBreakdown";
import useThreadCostSpans from "./useThreadCostSpans";
import { COSTED_SPANS_LIMIT } from "./helpers";
import { formatTokens } from "./format";

type ThreadCostBreakdownProps = {
  projectId: string;
  threadId: string;
  cost?: number;
};

const ThreadCostBreakdown: React.FC<ThreadCostBreakdownProps> = ({
  projectId,
  threadId,
  cost,
}) => {
  const result = useThreadCostSpans({ projectId, threadId });
  const scopeNote = [
    result.tracesTotal > result.tracesShown &&
      `Based on the first ${result.tracesShown} of ${result.tracesTotal} traces with a cost.`,
    result.isTruncated &&
      `Traces with more than ${formatTokens(
        COSTED_SPANS_LIMIT,
      )} spans with a cost count only their first ${formatTokens(
        COSTED_SPANS_LIMIT,
      )}.`,
  ]
    .filter(Boolean)
    .join(" ");

  return (
    <ModelCostBreakdown
      spans={result.spans}
      total={cost ?? 0}
      entity="thread"
      isPending={result.isPending}
      isError={result.isError}
      scopeNote={scopeNote || undefined}
    />
  );
};

export default ThreadCostBreakdown;
