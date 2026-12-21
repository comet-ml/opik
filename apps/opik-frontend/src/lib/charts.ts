import isNumber from "lodash/isNumber";

import { ChartConfig } from "@/ui/chart";
export type { ChartConfig };

type CalculateChartTruncateLength = {
  width: number;
  minWidth?: number;
  minLength?: number;
  charsPerWidth?: number;
};
export const calculateChartTruncateLength = ({
  width,
  minWidth = 400,
  minLength = 14,
  charsPerWidth = 0.35,
}: CalculateChartTruncateLength) => {
  if (width <= minWidth) {
    return minLength;
  }

  const extraWidth = width - minWidth;
  const extraChars = Math.floor(extraWidth * charsPerWidth);

  return minLength + extraChars;
};

export const truncateChartLabel = (value: string, maxLength: number = 14) => {
  return value.length > maxLength ? `${value.slice(0, maxLength)}...` : value;
};

type ChartDataPoint = Record<string, number | string | null>;

export const extractChartValues = (
  data: ChartDataPoint[],
  config: ChartConfig,
): number[] => {
  const keys = Object.keys(config);
  return data.flatMap((point) =>
    keys.map((key) => point[key]).filter((v): v is number => isNumber(v)),
  );
};

// Round steps within one power of ten: 1, 2, 2.5 or 5 times it, else the next power.
const ROUND_STEP_MULTIPLIERS = [1, 2, 2.5, 5];

// Without a visible axis, the grid has a fixed number of evenly spaced lines, from 0 to a round step above the data.
export const getEvenTicks = (max: number, count: number) => {
  const roughStep = Math.max(max, 1) / (count - 1);
  const magnitude = 10 ** Math.floor(Math.log10(roughStep));
  const multiplier =
    ROUND_STEP_MULTIPLIERS.find((m) => m * magnitude >= roughStep) ?? 10;
  return Array.from({ length: count }, (_, i) =>
    parseFloat((i * multiplier * magnitude).toFixed(10)),
  );
};
