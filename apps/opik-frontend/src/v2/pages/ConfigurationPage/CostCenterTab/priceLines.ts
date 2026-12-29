import {
  DrawerValues,
  ModelPriceRate,
  ModelPriceRow,
  PRICE_FIELDS,
  PriceField,
  rebaseRates,
} from "@/lib/model-prices";
import { RateLine } from "./RatePriceLine";

export type Line = {
  id: number;
  field: PriceField;
  value: string;
  locked: boolean;
  edited?: boolean;
};

export const rebaseLines = (
  lines: Line[],
  prices: DrawerValues["prices"],
  newId: () => number,
): Line[] => {
  const kept = lines.flatMap((line) => {
    const value = prices[line.field];
    if (value !== undefined) return [{ ...line, value }];
    return line.locked ? [] : [{ ...line, value: "" }];
  });
  const shown = new Set(kept.map((line) => line.field));
  const added = PRICE_FIELDS.filter(
    (field) => prices[field] !== undefined && !shown.has(field),
  ).map((field) => ({
    id: newId(),
    field,
    value: prices[field] ?? "",
    locked: true,
  }));
  return [...kept, ...added];
};

export const ratesOf = (row: ModelPriceRow | undefined): ModelPriceRate[] =>
  row?.kind === "alias" ? [] : (row?.custom_rates ?? []);

export const rateLinesOf = (
  rates: ModelPriceRate[],
  nextId: () => number,
): RateLine[] =>
  rates.map((rate) => ({
    id: nextId(),
    fieldKey: rate.field_key,
    rate: rate.rate,
  }));

export const rebasedRateLinesOf = (
  rateLines: RateLine[],
  base: ModelPriceRate[],
  theirs: ModelPriceRate[],
  newId: () => number,
): RateLine[] =>
  rebaseRates(
    base,
    rateLines.map((line) => ({
      id: line.id,
      field_key: line.fieldKey,
      rate: line.rate,
      isTyped: line.isTyped,
      pickedAsNew: line.pickedAsNew,
    })),
    theirs,
    (rate) => ({
      ...rate,
      id: newId(),
      isTyped: false,
      pickedAsNew: false,
    }),
  ).map((rate) => ({
    id: rate.id,
    fieldKey: rate.field_key,
    rate: rate.rate,
    isTyped: rate.isTyped,
    pickedAsNew: rate.pickedAsNew,
  }));
