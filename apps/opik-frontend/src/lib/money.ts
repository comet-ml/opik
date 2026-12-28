import isUndefined from "lodash/isUndefined";
import round from "lodash/round";
import isNull from "lodash/isNull";
import { formatNumberInK } from "@/lib/utils";

const MIN_DISPLAYED_COST = 0.01;
const CURRENCY = "$";
const PRECISION = 2;
const NO_VALUE = "N/A";

export type FormatCostOptions = {
  modifier?: "short" | "kFormat" | "full";
  noValue?: string;
  precision?: number;
};

export const formatCost = (
  value: number | string | undefined | null,
  {
    modifier,
    noValue = NO_VALUE,
    precision = PRECISION,
  }: FormatCostOptions = {},
) => {
  if (isUndefined(value) || isNull(value)) {
    return noValue;
  }

  const numValue = Number(value);

  if (modifier === "full") {
    return `${CURRENCY}${value}`;
  }

  if (numValue !== 0 && numValue < MIN_DISPLAYED_COST) {
    return `<${CURRENCY}${MIN_DISPLAYED_COST}`;
  }

  if (modifier === "kFormat") {
    return `${CURRENCY}${formatNumberInK(numValue, precision)}`;
  }

  // lodash's round shifts the decimal point before rounding, so 1.005 shows as $1.01 where toFixed alone gives
  // $1.00 from its binary value.
  return `${CURRENCY}${round(numValue, precision).toFixed(precision)}`;
};

// The stats API sends 0 when nothing it counted has a price, so here a 0 is a missing cost, not a free one.
export const formatCostStat = (value: number, options?: FormatCostOptions) =>
  formatCost(value || undefined, options);

const EXACT_COST_DIGITS = new Intl.NumberFormat("en-US", {
  maximumSignificantDigits: 6,
});

export const formatExactCost = (
  value: number | string | undefined | null,
  noValue = NO_VALUE,
) => {
  const numValue = Number(value);
  if (isUndefined(value) || isNull(value) || !Number.isFinite(numValue)) {
    return noValue;
  }
  const [integer, fraction = ""] = EXACT_COST_DIGITS.format(
    Math.abs(numValue),
  ).split(".");
  return `${numValue < 0 ? "-" : ""}${CURRENCY}${integer}.${fraction.padEnd(
    PRECISION,
    "0",
  )}`;
};
