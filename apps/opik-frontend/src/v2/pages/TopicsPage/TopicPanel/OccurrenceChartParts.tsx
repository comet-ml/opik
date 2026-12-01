import React from "react";
import { ChartTooltipRenderHeaderArguments } from "@/shared/Charts/ChartTooltipContent/ChartTooltipContent";
import { formatTopicDate } from "@/v2/pages/TopicsPage/helpers/format";

type XTickProps = {
  x?: number;
  y?: number;
  index?: number;
  visibleTicksCount?: number;
  payload?: { value: string };
};

const getTickAnchor = (index: number, count: number) => {
  if (index === 0) return "start";
  if (index === count - 1) return "end";
  return "middle";
};

// The first label starts at the chart's left edge and the last ends at its right edge, so neither is cut.
export const renderOccurrenceXTick = ({
  x,
  y,
  index = 0,
  visibleTicksCount = 0,
  payload,
}: XTickProps) => (
  <text
    x={x}
    y={y}
    dy="0.71em"
    textAnchor={getTickAnchor(index, visibleTicksCount)}
    fill="hsl(var(--muted-slate))"
    fontSize={10}
    fontWeight={300}
  >
    {payload ? formatTopicDate(payload.value) : null}
  </text>
);

// The tooltip names the day as the x-axis does ("Nov 09"), not as the raw YYYY-MM-DD.
export const renderOccurrenceTooltipHeader = ({
  payload,
}: ChartTooltipRenderHeaderArguments) => {
  const day = payload?.[0]?.payload?.day;
  return (
    <div className="comet-body-xs-accented truncate pb-1.5">
      {day ? formatTopicDate(day) : null}
    </div>
  );
};
