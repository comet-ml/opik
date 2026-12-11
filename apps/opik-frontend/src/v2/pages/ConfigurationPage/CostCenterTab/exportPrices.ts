import mapValues from "lodash/mapValues";
import {
  ANY_PROVIDER_LABEL,
  catalogTypeLabel,
  CatalogEntry,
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

export const toExportRows = (entries: CatalogEntry[]) =>
  entries.map((entry) => {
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
  });

export const toCsvExportRows = (entries: CatalogEntry[]) =>
  toExportRows(entries).map((row) => mapValues(row, escapeCsvFormula));
