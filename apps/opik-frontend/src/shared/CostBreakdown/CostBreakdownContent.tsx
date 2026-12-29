import React from "react";
import { ExternalLink } from "lucide-react";
import { Button } from "@/ui/button";
import { buildDocsUrl } from "@/lib/utils";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import SpanCostBreakdown from "./SpanCostBreakdown";
import ThreadCostBreakdown from "./ThreadCostBreakdown";
import TraceCostBreakdown from "./TraceCostBreakdown";
import CostCenterLink from "./CostCenterLink";
import { CostBreakdownTarget } from "./types";

type CostBreakdownContentProps = {
  target: CostBreakdownTarget;
};

const CostBreakdownBody: React.FC<CostBreakdownContentProps> = ({ target }) => {
  if (target.kind === "span") return <SpanCostBreakdown span={target.span} />;
  if (target.kind === "trace") {
    return (
      <TraceCostBreakdown
        projectId={target.projectId}
        traceId={target.traceId}
        cost={target.cost}
        spans={target.spans}
      />
    );
  }
  return (
    <ThreadCostBreakdown
      projectId={target.projectId}
      threadId={target.threadId}
      cost={target.cost}
    />
  );
};

const CostBreakdownContent: React.FC<CostBreakdownContentProps> = ({
  target,
}) => (
  <>
    <CostBreakdownBody target={target} />
    <div className="flex flex-wrap items-center justify-between gap-x-4 border-t px-4 py-2">
      <CostCenterLink action="manage prices" />
      <Button variant="link" size="2xs" className="px-0" asChild>
        <a
          href={buildDocsUrl(
            "/tracing/advanced/cost-center",
            "#how-costs-are-computed",
          )}
          target="_blank"
          rel="noreferrer"
          onClick={() =>
            trackEvent(OpikEvent.COST_BREAKDOWN_DOCS_CLICKED, {
              entity_type: target.kind,
            })
          }
        >
          How costs are computed
          <ExternalLink className="ml-0.5 size-3 shrink-0" />
        </a>
      </Button>
    </div>
  </>
);

export default CostBreakdownContent;
