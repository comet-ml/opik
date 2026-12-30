import React, { useCallback, useMemo } from "react";
import { TopicStats } from "@/types/topics";
import { ChartConfig } from "@/ui/chart";
import { ChartTooltipRenderHeaderArguments } from "@/shared/Charts/ChartTooltipContent/ChartTooltipContent";
import LineChart from "@/shared/Charts/LineChart/LineChart";
import {
  formatOccurrenceYTick,
  renderOccurrenceTooltipHeader,
  renderOccurrenceXTick,
  XTickProps,
} from "@/v2/pages/TopicsPage/TopicPanel/OccurrenceChartParts";
import TopicSection from "@/v2/pages/TopicsPage/TopicPanel/TopicSection";
import { formatTraceCount } from "@/v2/pages/TopicsPage/helpers/format";
import {
  pickEvenTicks,
  toChartOccurrencePoints,
} from "@/v2/pages/TopicsPage/helpers/series";

const CONFIG: ChartConfig = {
  traces: { label: "Traces", color: "hsl(var(--primary))" },
};

// Five day labels from the first labelled day to the last, 10/12 light.
const X_TICK_COUNT = 5;
// As in the design: the fill fades out over most of the area's height.
const AREA_FILL = { opacity: 0.2, fadeOffset: "80%" };

type TopicOccurrenceProps = {
  topic: TopicStats;
  labelledFrom?: string;
};

const TopicOccurrence: React.FC<TopicOccurrenceProps> = ({
  topic,
  labelledFrom,
}) => {
  const points = useMemo(
    () => toChartOccurrencePoints(topic.series, labelledFrom),
    [topic.series, labelledFrom],
  );
  const todayDay = points.find(({ isToday }) => isToday)?.day;
  const data = useMemo(
    () => points.map(({ day, traces }) => ({ day, traces })),
    [points],
  );
  const renderTooltipHeader = useCallback(
    (args: ChartTooltipRenderHeaderArguments) =>
      renderOccurrenceTooltipHeader({ ...args, todayDay }),
    [todayDay],
  );
  const xAxisProps = useMemo(
    () => ({
      // A one-day chart repeats its day; label it once.
      ticks: pickEvenTicks(
        Array.from(new Set(data.map(({ day }) => day))),
        X_TICK_COUNT,
      ),
      interval: 0 as const,
      tick: (props: XTickProps) =>
        renderOccurrenceXTick({ ...props, todayDay }),
      // Labels 4 px under the grid, 8 px of room under them, as in the design.
      height: 19,
      tickSize: 0,
      tickMargin: 7,
    }),
    [data, todayDay],
  );

  return (
    <TopicSection title="Occurrence over time" className="py-2">
      <div
        className="pt-1"
        role="img"
        aria-label={`Traces per day for ${
          topic.name
        } over the last 30 days, ${formatTraceCount(topic.count)} in total`}
      >
        <LineChart
          chartId="topic-occurrence"
          config={CONFIG}
          data={data}
          xAxisKey="day"
          renderTooltipHeader={renderTooltipHeader}
          showLegend={false}
          evenYTicks
          customYTickFormatter={formatOccurrenceYTick}
          areaFill={AREA_FILL}
          xAxisProps={xAxisProps}
          className="h-[95px] w-full"
        />
      </div>
    </TopicSection>
  );
};

export default TopicOccurrence;
