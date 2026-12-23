import React from "react";
import { getSparklinePaths } from "@/v2/pages/TopicsPage/helpers/sparkline";

// Drawn in a fixed box and stretched to the card's width; the stroke keeps its width.
const WIDTH = 300;
const HEIGHT = 35;

type TopicSparklineProps = {
  values: (number | null)[];
};

const TopicSparkline: React.FC<TopicSparklineProps> = ({ values }) => {
  const { line, area } = getSparklinePaths(values, WIDTH, HEIGHT);
  return (
    <svg
      viewBox={`0 0 ${WIDTH} ${HEIGHT}`}
      preserveAspectRatio="none"
      className="block h-[35px] w-full overflow-visible"
      aria-hidden
    >
      <path d={area} className="fill-primary-100" />
      <path
        d={line}
        fill="none"
        className="stroke-primary"
        strokeWidth={1.5}
        vectorEffect="non-scaling-stroke"
      />
    </svg>
  );
};

export default TopicSparkline;
