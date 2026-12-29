import { Dispatch, SetStateAction, useState } from "react";
import {
  CatalogEntry,
  CopySource,
  CopySourceOf,
  ModelPriceRow,
  PRICE_FIELDS,
  canonicalPrice,
  canonicalRates,
  identityOf,
  rebasePrices,
} from "@/lib/model-prices";
import { RateLine } from "./RatePriceLine";
import {
  Line,
  rateLinesOf,
  rebaseLines,
  rebasedRateLinesOf,
} from "./priceLines";

export type Copied = CopySource & { key: string };

type CopyTarget = { model: string; provider: string };

const NOTHING_COPIED: Copied = { key: "", from: "", prices: {}, rates: [] };

// Marked edited so followInheritedCache leaves them alone: a copied price is this model's own, not a built-in one to
// keep in step with its input price.
export const copiedLinesOf = (
  prices: CopySource["prices"],
  newId: () => number,
): Line[] =>
  PRICE_FIELDS.filter((field) => prices[field]).map((field) => ({
    id: newId(),
    field,
    value: prices[field] ?? "",
    locked: true,
    edited: true,
  }));

const copyFingerprintOf = (copy: CopySource) =>
  JSON.stringify([
    PRICE_FIELDS.map((field) => canonicalPrice(copy.prices[field])),
    canonicalRates(copy.rates),
  ]);

// A saved alias whose target the catalog no longer prices still shows the prices it was saved with.
const copyOf = (
  copySourceOf: CopySourceOf,
  entry: CatalogEntry | undefined,
  target: CopyTarget,
  ownProvider: string,
): Copied => {
  const found =
    copySourceOf(target, ownProvider) ??
    (entry?.row?.kind === "alias" &&
    entry.aliasPrices &&
    identityOf(target) ===
      identityOf({
        model: entry.row.alias_of?.model ?? "",
        provider: entry.row.alias_of?.provider ?? "",
      })
      ? {
          from: `saved:${identityOf(target)}`,
          prices: entry.aliasPrices,
          rates: [],
        }
      : undefined);
  return found ? { ...found, key: found.from } : NOTHING_COPIED;
};

export const openingCopyOf = (
  entry: CatalogEntry | undefined,
  copySourceOf: CopySourceOf,
): Copied =>
  entry?.row?.kind === "alias"
    ? copyOf(
        copySourceOf,
        entry,
        {
          model: entry.row.alias_of?.model?.trim() ?? "",
          provider: entry.row.alias_of?.provider?.trim() ?? "",
        },
        entry.provider.trim(),
      )
    : NOTHING_COPIED;

type UseCopiedPricesProps = {
  opening: Copied;
  entry?: CatalogEntry;
  kind: ModelPriceRow["kind"];
  target: CopyTarget;
  ownProvider: string;
  copySourceOf: CopySourceOf;
  lines: Line[];
  setLines: Dispatch<SetStateAction<Line[]>>;
  rateLines: RateLine[];
  setRateLines: Dispatch<SetStateAction<RateLine[]>>;
  newId: () => number;
  rateKeyOf: (fieldKey: string) => string;
};

// The prices a model copies from another one. The copy is keyed on the row it comes from, so retyping either
// provider keeps the prices typed over it while the same row is found.
const useCopiedPrices = ({
  opening,
  entry,
  kind,
  target,
  ownProvider,
  copySourceOf,
  lines,
  setLines,
  rateLines,
  setRateLines,
  newId,
  rateKeyOf,
}: UseCopiedPricesProps) => {
  const [copied, setCopied] = useState(opening);
  const sourceOf = (copyTarget: CopyTarget) =>
    copyOf(
      copySourceOf,
      entry,
      { model: copyTarget.model.trim(), provider: copyTarget.provider.trim() },
      ownProvider.trim(),
    );
  const source = kind === "alias" ? sourceOf(target) : copied;
  // Set while rendering, not in an effect, so the form never shows a frame of the old source's prices. A target that
  // finds no row, as while its provider is retyped, keeps the copy and the prices typed over it, hidden until the same
  // row is found again.
  if (source.key && source.key !== copied.key) {
    setCopied(source);
    setLines(copiedLinesOf(source.prices, newId));
    setRateLines(rateLinesOf(source.rates, newId));
  } else if (
    source.key === copied.key &&
    copyFingerprintOf(source) !== copyFingerprintOf(copied)
  ) {
    // The model copied from got new prices while the drawer was open: a price still as copied takes the new one, and
    // an edited one stays.
    const shown = Object.fromEntries(
      lines.map((line) => [line.field, line.value]),
    );
    setCopied(source);
    setLines(
      rebaseLines(
        lines,
        rebasePrices(copied.prices, shown, source.prices),
        newId,
      ).map((line) => ({ ...line, edited: true })),
    );
    setRateLines(
      rebasedRateLinesOf(rateLines, copied.rates, source.rates, newId),
    );
  }
  const ratesKeyOf = (rates: { fieldKey: string; rate: string }[]) =>
    rates
      .filter((rate) => rate.rate.trim())
      .map((rate) => `${rateKeyOf(rate.fieldKey)}=${canonicalPrice(rate.rate)}`)
      .sort()
      .join();
  const isCopyShown =
    kind === "alias" && Boolean(copied.key) && source.key === copied.key;
  const isCopyEdited =
    isCopyShown &&
    (PRICE_FIELDS.some(
      (field) =>
        canonicalPrice(lines.find((line) => line.field === field)?.value) !==
        canonicalPrice(copied.prices[field]),
    ) ||
      ratesKeyOf(rateLines) !==
        ratesKeyOf(
          copied.rates.map((rate) => ({
            fieldKey: rate.field_key,
            rate: rate.rate,
          })),
        ));
  // A copy left as it is stays tied to the model it came from, and follows its price changes; an edit to any of its
  // prices saves them as this model's own.
  const rowKind: ModelPriceRow["kind"] =
    kind === "alias" && !isCopyEdited ? "alias" : "fixed";

  return {
    isCopyShown,
    rowKind,
    findsCopy: (copyTarget: CopyTarget) => Boolean(sourceOf(copyTarget).key),
    forgetCopy: () => setCopied(NOTHING_COPIED),
  };
};

export default useCopiedPrices;
