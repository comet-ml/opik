import React from "react";
import { ChartTooltipRenderHeaderArguments } from "@/shared/Charts/ChartTooltipContent/ChartTooltipContent";
import { TODAY_SO_FAR } from "@/v2/pages/TopicsPage/constants";
import {
  formatTopicDate,
  formatTraceCount,
} from "@/v2/pages/TopicsPage/helpers/format";

export type XTickProps = {
  x?: number;
  y?: number;
  index?: number;
  visibleTicksCount?: number;
  payload?: { value: string };
  // The day of today's point, when the chart shows it; its label is TODAY_SO_FAR.
  todayDay?: string;
};

// The x-axis and the tooltip name a day the same way: "Nov 09", or TODAY_SO_FAR for today's point.
const formatOccurrenceDay = (day: string, todayDay?: string) =>
  day === todayDay ? TODAY_SO_FAR : formatTopicDate(day);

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
    {payload ? formatOccurrenceDay(payload.value, todayDay) : null}
  </text>
);

// A low maximum splits the axis into fractions, and a count has none: only the whole ticks get a label. The default
// format rounds them, so a topic with one trace a day would read 0, 0, 1, 1, 1.
export const formatOccurrenceYTick = (value: number) =>
  Number.isInteger(value) ? formatTraceCount(value) : "";

// The tooltip names the day as the x-axis does, not as the raw YYYY-MM-DD.
export const renderOccurrenceTooltipHeader = ({
  payload,
  todayDay,
}: ChartTooltipRenderHeaderArguments & { todayDay?: string }) => {
  const day = payload?.[0]?.payload?.day;
  return (
    <div className="comet-body-xs-accented truncate pb-1.5">
      {day ? formatOccurrenceDay(day, todayDay) : null}
    </div>
  );
};
