import React from "react";
import { ChartTooltipRenderHeaderArguments } from "@/shared/Charts/ChartTooltipContent/ChartTooltipContent";
import { TODAY_SO_FAR } from "@/v2/pages/TopicsPage/constants";
import { formatTopicDate } from "@/v2/pages/TopicsPage/helpers/format";

export type XTickProps = {
  x?: number;
  y?: number;
  index?: number;
  visibleTicksCount?: number;
  payload?: { value: string };
  // The day of today's point, when the chart shows it; its label is TODAY_SO_FAR.
  todayDay?: string;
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
  todayDay,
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
    {payload
      ? payload.value === todayDay
        ? TODAY_SO_FAR
        : formatTopicDate(payload.value)
      : null}
  </text>
);

// The tooltip names the day as the x-axis does ("Nov 09"), not as the raw YYYY-MM-DD; today's point is TODAY_SO_FAR.
export const renderOccurrenceTooltipHeader = ({
  payload,
  todayDay,
}: ChartTooltipRenderHeaderArguments & { todayDay?: string }) => {
  const day = payload?.[0]?.payload?.day;
  return (
    <div className="comet-body-xs-accented truncate pb-1.5">
      {day ? (day === todayDay ? TODAY_SO_FAR : formatTopicDate(day)) : null}
    </div>
  );
};
