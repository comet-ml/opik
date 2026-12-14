import mapValues from "lodash/mapValues";
import {
  ANY_PROVIDER_LABEL,
  catalogTypeLabel,
  CatalogEntry,
  ModelPriceFieldDef,
  ModelPriceRate,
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
    type: catalogTypeLabel(entry.type),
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

const ratesOf = (entry: CatalogEntry): ModelPriceRate[] =>
  (entry.row?.custom_rates ?? []).map((rate) => ({
    field_key: rate.field_key,
    rate: rate.rate,
  }));

export const toExportRows = (
  entries: CatalogEntry[],
  customRatesEnabled: boolean,
): Record<string, string | ModelPriceRate[]>[] =>
  entries.map((entry) =>
    customRatesEnabled
      ? { ...columnsOf(entry), custom_rates: ratesOf(entry) }
      : columnsOf(entry),
  );

// One cell per row, like "web_search_requests=10/1000; image_count=0.04/1": USD per the units after the slash.
export const toCsvExportRows = (
  entries: CatalogEntry[],
  fields: ModelPriceFieldDef[],
  customRatesEnabled: boolean,
): Record<string, string>[] => {
  const ratePer = new Map(
    fields.map((field) => [field.field_key, field.rate_per]),
  );
  const rows = customRatesEnabled
    ? entries.map((entry) => ({
        ...columnsOf(entry),
        custom_rates: ratesOf(entry)
          .map((rate) => {
            const per = ratePer.get(rate.field_key);
            return `${rate.field_key}=${canonicalPrice(rate.rate)}${
              per === undefined ? "" : `/${per}`
            }`;
          })
          .join("; "),
      }))
    : entries.map(columnsOf);
  return rows.map((row) => mapValues(row, escapeCsvFormula));
};
