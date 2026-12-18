import type {
  BuiltInPrice,
  ModelPriceRate,
  ModelPriceRow,
  PriceField,
} from "./types";
import { CACHE_FIELDS, PRICE_FIELDS } from "./types";

const DECIMAL = /^-?(\d+\.?\d*|\.\d+)$/;

const text = (value?: string | null) => (value ?? "").trim();

export const isDecimal = (value: string) => DECIMAL.test(value.trim());

export const canonicalPrice = (value?: string | null): string => {
  const trimmed = text(value);
  if (!isDecimal(trimmed)) {
    return trimmed;
  }
  const negative = trimmed.startsWith("-");
  const [rawInteger, rawFraction = ""] = trimmed.replace("-", "").split(".");
  const integer = rawInteger.replace(/^0+(?=\d)/, "") || "0";
  const fraction = rawFraction.replace(/0+$/, "");
  const plain = fraction ? `${integer}.${fraction}` : integer;
  return negative && plain !== "0" ? `-${plain}` : plain;
};

export const shiftDecimalLeft = (digits: string, places: number) => {
  const [integer, fraction = ""] = digits.split(".");
  const padded = integer.padStart(places + 1, "0");
  const head = padded.slice(0, padded.length - places);
  const tail = padded.slice(padded.length - places) + fraction;
  return canonicalPrice(`${head}.${tail}`);
};

// Whole numbers in BigInt, so the product is exact: as floats, 0.07 * 3 is 0.21000000000000002.
export const multipliedBy = (digits: string, factor: number) => {
  const [integer, fraction = ""] = digits.split(".");
  const product = (BigInt(integer + fraction) * BigInt(factor))
    .toString()
    .padStart(fraction.length + 1, "0");
  const point = product.length - fraction.length;
  return canonicalPrice(`${product.slice(0, point)}.${product.slice(point)}`);
};

export const isPriceEdited = (
  base?: string | null,
  mine?: string | null,
): boolean => canonicalPrice(mine) !== canonicalPrice(base);

// Rates in one order with canonical numbers, so two lists that bill the same compare equal.
export const byFieldKey = (
  left: { field_key: string },
  right: { field_key: string },
) => left.field_key.localeCompare(right.field_key);

export const canonicalRates = (
  rates?: ModelPriceRate[] | null,
): ModelPriceRate[] =>
  (rates ?? [])
    .map((rate) => ({
      field_key: text(rate.field_key),
      rate: canonicalPrice(rate.rate),
    }))
    .sort(byFieldKey);

export const toEditableRow = (row: ModelPriceRow): ModelPriceRow => {
  const editable: ModelPriceRow = {
    model: text(row.model),
    provider: text(row.provider),
    kind: row.kind,
  };
  if (row.kind === "alias") {
    editable.alias_of = {
      model: text(row.alias_of?.model),
      provider: text(row.alias_of?.provider),
    };
  } else {
    PRICE_FIELDS.forEach((field) => {
      const price = canonicalPrice(row[field]);
      if (price) {
        editable[field] = price;
      }
    });
    // A row sent without custom_rates keeps its saved rates, so only a list the row carries is sent, even an
    // empty one, which clears them. An alias bills its target's rates and keeps none.
    if (Array.isArray(row.custom_rates)) {
      editable.custom_rates = canonicalRates(row.custom_rates);
    }
  }
  const note = text(row.note);
  if (note) {
    editable.note = note;
  }
  return editable;
};

const EDITABLE_FIELDS: (keyof ModelPriceRow)[] = [
  "model",
  "provider",
  "kind",
  ...PRICE_FIELDS,
  "alias_of",
  "custom_rates",
  "note",
];

const comparable = (row: ModelPriceRow, field: keyof ModelPriceRow) => {
  if (field === "alias_of") {
    return JSON.stringify([
      text(row.alias_of?.model),
      text(row.alias_of?.provider),
    ]);
  }
  if (field === "custom_rates") {
    return row.kind === "alias"
      ? "[]"
      : JSON.stringify(canonicalRates(row.custom_rates));
  }
  const value = row[field] as string | null | undefined;
  return (PRICE_FIELDS as string[]).includes(field)
    ? canonicalPrice(value)
    : text(value);
};

export const changedFields = (
  saved: ModelPriceRow,
  row: ModelPriceRow,
): Partial<ModelPriceRow> => {
  const changes: Partial<ModelPriceRow> = {};
  EDITABLE_FIELDS.forEach((field) => {
    if (comparable(saved, field) !== comparable(row, field)) {
      Object.assign(changes, { [field]: row[field] });
    }
  });
  return changes;
};

// No rates and an empty list bill the same, so they're the same row.
const comparableRow = (row: ModelPriceRow) => {
  const editable = toEditableRow(row);
  if (editable.custom_rates?.length === 0) delete editable.custom_rates;
  return JSON.stringify(editable);
};

export const isSameRow = (left: ModelPriceRow, right: ModelPriceRow) =>
  comparableRow(left) === comparableRow(right);

export const identityOf = (row: Pick<ModelPriceRow, "model" | "provider">) =>
  `${text(row.model).toLowerCase()}|${text(row.provider).toLowerCase()}`;

// Opik prices a span by the model name after its first "/", so "azure/gpt-4.1-mini" and "gpt-4.1-mini" on
// azure are one price. The backend has saved either form, so a saved row is matched by this key, not its name.
export const lookupKeyOf = (model?: string | null) => {
  const name = text(model).toLowerCase();
  return name.slice(name.indexOf("/") + 1);
};

export const priceKeyOf = (row: Pick<ModelPriceRow, "model" | "provider">) =>
  `${lookupKeyOf(row.model)}|${text(row.provider).toLowerCase()}`;

// ProviderRegistry's names for providers that clients spell differently.
const PROVIDER_ALIASES: Record<string, string> = {
  google_ai: "gemini",
  google_vertexai: "vertex_ai-language-models",
  anthropic_vertexai: "vertex_ai-anthropic_models",
  "vertex-ai": "vertex_ai-language-models",
  moonshotai: "moonshot",
  "z-ai": "zai",
  together: "together_ai",
};

// When a row's own provider files no built-in price for it, with or without its
// vendor prefix, the backend falls back to the vendor its name starts with:
// perplexity/sonar on custom-llm is priced over Perplexity's sonar. A row for
// any provider has no such base.
export const vendorPriceKeyOf = (
  row: Pick<ModelPriceRow, "model" | "provider">,
) => {
  const name = text(row.model).toLowerCase();
  const provider = text(row.provider).toLowerCase();
  const slash = name.indexOf("/");
  if (!provider || slash <= 0) return undefined;
  const prefix = name.slice(0, slash).trim();
  const vendor = PROVIDER_ALIASES[prefix] ?? prefix;
  return vendor === provider ? undefined : `${lookupKeyOf(name)}|${vendor}`;
};

type RowPrices = Partial<Record<PriceField, string | null>>;

export const isFreeInput = (inputPrice?: string | null) =>
  canonicalPrice(inputPrice) === "0";

// The backend bills a cache rate that a row with a free input leaves out or
// sets to 0 at 0, not at the built-in rate.
export const isFreeCache = (row: RowPrices, field: PriceField) =>
  CACHE_FIELDS.includes(field) &&
  ["", "0"].includes(canonicalPrice(row[field])) &&
  isFreeInput(row.input_price);

// A fixed row needs a token price or a custom rate, so one that shows neither has rates the list leaves out while
// custom rates are off, and pricing skips it until they're back on.
export const isSetAside = (row: ModelPriceRow) =>
  row.kind === "fixed" &&
  !row.custom_rates?.length &&
  PRICE_FIELDS.every((field) => !canonicalPrice(row[field]));

export const inheritedPrice = (
  builtIn: BuiltInPrice | undefined,
  row: RowPrices,
  field: PriceField,
) => {
  const price = builtIn?.[field];
  return price && isFreeCache(row, field) ? "0" : price;
};

// With custom rates off the server leaves them out, so a fixed row with no token price is one its rates alone price:
// saving or deleting it as shown would drop rates it still has.
export const isSetAsideRow = (
  row: ModelPriceRow | undefined,
  customRatesEnabled: boolean | undefined,
) =>
  !customRatesEnabled &&
  row?.kind === "fixed" &&
  PRICE_FIELDS.every((field) => !canonicalPrice(row[field]));
