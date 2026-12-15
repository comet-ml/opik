import React from "react";
import { TimerOff } from "lucide-react";
import { Tag } from "@/ui/tag";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";

const IgnoresTimeRangeTag: React.FC = () => (
  <TooltipWrapper content="Experiment widgets show their results regardless of the dashboard time range">
    <Tag variant="gray" size="sm" className="flex shrink-0 items-center gap-1">
      <TimerOff className="size-3" />
      Ignores time range
    </Tag>
  </TooltipWrapper>
);

export default IgnoresTimeRangeTag;
