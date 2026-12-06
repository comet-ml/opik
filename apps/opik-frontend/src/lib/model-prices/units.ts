import type { PricedFieldCategory, PricedFieldUnit } from "./types";

const UNIT_NAMES: Record<PricedFieldUnit, [string, string]> = {
  second: ["second", "seconds"],
  millisecond: ["millisecond", "milliseconds"],
  minute: ["minute", "minutes"],
  character: ["character", "characters"],
  image: ["image", "images"],
  frame: ["frame", "frames"],
  request: ["request", "requests"],
  token: ["token", "tokens"],
  unit: ["unit", "units"],
};

export const PRICED_FIELD_UNITS: PricedFieldUnit[] = [
  "second",
  "millisecond",
  "minute",
  "character",
  "image",
  "frame",
  "request",
  "token",
  "unit",
];

export const PRICED_FIELD_CATEGORIES: PricedFieldCategory[] = [
  "audio",
  "video",
  "image",
  "request",
  "other",
];

export const PRICED_FIELD_CATEGORY_LABELS: Record<PricedFieldCategory, string> =
  {
    audio: "Audio",
    video: "Video",
    image: "Image",
    request: "Requests",
    other: "Other",
  };

// A unit the backend added after this screen was built still reads, as its own name.
export const unitName = (unit: string, count: number) => {
  const names = UNIT_NAMES[unit as PricedFieldUnit];
  if (!names) return unit;
  return count === 1 ? names[0] : names[1];
};

const COMPACT_STEPS: [number, string][] = [
  [1_000_000_000, "B"],
  [1_000_000, "M"],
  [1_000, "K"],
];

// 1 → "second", 1000 → "1K requests", 1000000 → "1M tokens", 60 → "60 seconds": what a rate is quoted per.
export const describeRatePer = (ratePer: number, unit: string) => {
  if (ratePer === 1) return unitName(unit, 1);
  const step = COMPACT_STEPS.find(
    ([size]) => ratePer >= size && ratePer % size === 0,
  );
  const count = step
    ? `${(ratePer / step[0]).toLocaleString("en-US")}${step[1]}`
    : ratePer.toLocaleString("en-US");
  return `${count} ${unitName(unit, ratePer)}`;
};

// 8 → "8 seconds", 1200 → "1,200 requests".
export const describeAmount = (amount: number, unit: string) =>
  `${amount.toLocaleString("en-US")} ${unitName(unit, amount)}`;
