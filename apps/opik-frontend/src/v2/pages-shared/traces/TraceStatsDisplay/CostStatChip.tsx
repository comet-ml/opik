import React from "react";
import { Coins, Maximize2 } from "lucide-react";

import CostBreakdownHoverCard, {
  useHasCostBreakdown,
} from "@/shared/CostBreakdown/CostBreakdownHoverCard";
import { CostBreakdownTarget } from "@/shared/CostBreakdown/types";
import StatChip from "@/v2/pages-shared/traces/TraceStatsDisplay/StatChip";
import { formatCost } from "@/lib/money";

type CostStatChipProps = {
  cost?: number;
  target?: CostBreakdownTarget;
};

const CostStatChip: React.FC<CostStatChipProps> = ({ cost, target }) => {
  const hasBreakdown = useHasCostBreakdown(target);

  return (
    <CostBreakdownHoverCard
      target={target}
      tooltip={`Estimated cost ${formatCost(cost, { modifier: "full" })}`}
    >
      <StatChip>
        <Coins className="size-3.5 shrink-0 text-muted-slate" />
        {formatCost(cost)}
        {hasBreakdown && (
          <Maximize2 className="size-3.5 shrink-0 text-muted-slate" />
        )}
      </StatChip>
    </CostBreakdownHoverCard>
  );
};

export default CostStatChip;
