import mapValues from "lodash/mapValues";
import {
  ANY_PROVIDER_LABEL,
  CATALOG_TYPE_LABELS,
  CUSTOM_RATE_UNITS_KEY,
  isCatalogType,
  CatalogEntry,
  ModelPriceFieldDef,
  ModelPriceRate,
  PricedFieldUnit,
  PRICE_FIELDS,
  PRICE_FILE_COLUMNS,
  PriceField,
  canonicalPrice,
  describeAliasTarget,
  describePricedBy,
  escapeCsvFormula,
  priceColumnOf,
} from "@/lib/model-prices";

// An organization row writes only the rates it sets itself. Writing the
// built-in rates it inherits would make re-importing the file save them as
// the organization's own, and the row would stop following built-in updates.
const exportedPrices = (
  entry: CatalogEntry,
): Partial<Record<PriceField, string>> | undefined => {
  if (entry.row?.kind === "alias") return entry.aliasPrices;
  if (!entry.row) return entry.prices;
  const { row } = entry;
  return Object.fromEntries(
    PRICE_FIELDS.map((field) => [field, canonicalPrice(row[field])]),
  );
};

const columnsOf = (entry: CatalogEntry): Record<string, string> => {
  const isAlias = entry.row?.kind === "alias";
  const prices = exportedPrices(entry);
  const cells: Record<string, string> = {
    model: entry.model,
    provider: entry.provider || ANY_PROVIDER_LABEL,
    type: isCatalogType(entry.type)
      ? CATALOG_TYPE_LABELS[entry.type]
      : entry.type,
    priced_like: isAlias && entry.row ? describeAliasTarget(entry.row) : "",
    note:
      entry.row?.note?.trim() ??
      (entry.pricedBy ? describePricedBy(entry.pricedBy) : ""),
    last_updated_at: entry.lastUpdatedAt ?? "",
  };
  PRICE_FIELDS.forEach((field) => {
    cells[priceColumnOf(field)] = prices?.[field] ?? "";
  });
  // The upload refuses a column it doesn't know, so the export writes exactly the columns the upload reads.
  return Object.fromEntries(
    PRICE_FILE_COLUMNS.map((column) => [column, cells[column] ?? ""]),
  );
};

type ExportedRate = ModelPriceRate & {
  rate_per?: number;
  unit?: PricedFieldUnit;
};

const fieldOf = (fields: ModelPriceFieldDef[]) => {
  const byKey = new Map(fields.map((field) => [field.field_key, field]));
  return (rate: ModelPriceRate) => byKey.get(rate.field_key);
};

const ratesOf = (entry: CatalogEntry): ModelPriceRate[] =>
  (entry.row?.custom_rates ?? []).map((rate) => ({
    field_key: rate.field_key,
    rate: rate.rate,
  }));

// With what each rate is quoted per and its unit, so a file taken to another organization adds its fields at the same
// scale and in the same unit.
export const toExportRows = (
  entries: CatalogEntry[],
  customRatesEnabled: boolean,
  fields: ModelPriceFieldDef[] = [],
): Record<string, string | ExportedRate[]>[] => {
  const fieldOfRate = fieldOf(fields);
  return entries.map((entry) =>
    customRatesEnabled
      ? {
          ...columnsOf(entry),
          custom_rates: ratesOf(entry).map((rate) => {
            const field = fieldOfRate(rate);
            return field
              ? { ...rate, rate_per: field.rate_per, unit: field.unit }
              : rate;
          }),
        }
      : columnsOf(entry),
  );
};

// One cell per row, like "web_search_requests=10/1000; image_count=0.04/1": USD per the units after the slash, and one
// with their units, like "web_search_requests=request; image_count=image".
export const toCsvExportRows = (
  entries: CatalogEntry[],
  fields: ModelPriceFieldDef[],
  customRatesEnabled: boolean,
): Record<string, string>[] => {
  const fieldOfRate = fieldOf(fields);
  const rows = customRatesEnabled
    ? entries.map((entry) => {
        const rates = ratesOf(entry);
        return {
          ...columnsOf(entry),
          custom_rates: rates
            .map((rate) => {
              const per = fieldOfRate(rate)?.rate_per;
              return `${rate.field_key}=${canonicalPrice(rate.rate)}${
                per === undefined ? "" : `/${per}`
              }`;
            })
            .join("; "),
          [CUSTOM_RATE_UNITS_KEY]: rates
            .flatMap((rate) => {
              const unit = fieldOfRate(rate)?.unit;
              return unit ? [`${rate.field_key}=${unit}`] : [];
            })
            .join("; "),
        };
      })
    : entries.map(columnsOf);
  return rows.map((row) => mapValues(row, escapeCsvFormula));
};
