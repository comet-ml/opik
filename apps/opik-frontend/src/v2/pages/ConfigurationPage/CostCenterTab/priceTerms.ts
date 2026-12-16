import {
  BuiltInPrice,
  CACHE_FIELDS,
  ModelPriceRow,
  PRICE_FIELDS,
  PriceField,
  canonicalPrice,
  inheritedPrice,
  isDecimal,
  overrideFields,
} from "@/lib/model-prices";

export type Prices = Partial<Record<PriceField, string>>;

export type Term = { price?: string; source?: string };

// Follows the backend's cost calculation on the row as it will be saved: a
// field left empty or at the built-in price keeps the built-in price (0 for a
// cache price when input is free), and a cache price that is set nowhere falls
// back to the input price.
export const termOf = (
  field: PriceField,
  saved: Prices,
  builtIn?: BuiltInPrice,
): Term => {
  const own = canonicalPrice(saved[field]);
  if (own && isDecimal(own)) return { price: own };
  const inherited = inheritedPrice(builtIn, saved, field);
  if (inherited) {
    return {
      price: inherited,
      source: inherited === builtIn?.[field] ? "built-in" : "free input",
    };
  }
  if (CACHE_FIELDS.includes(field)) {
    return {
      price: termOf("input_price", saved, builtIn).price,
      source: "input price",
    };
  }
  return { source: "no price" };
};

export const isCharged = (price?: string) => Number(price) > 0;

export const savedPricesOf = (
  prices: Prices,
  builtIn?: BuiltInPrice,
  savedRow?: ModelPriceRow,
) => (builtIn ? overrideFields(builtIn, prices, savedRow) : prices);

// The token prices a span of the model pays, as the formula reads them: its own or the built-in one, leaving out a
// cache price that only falls back to the input price.
export const chargedPriceFieldsOf = (
  prices: Prices,
  builtIn?: BuiltInPrice,
  savedRow?: ModelPriceRow,
) => {
  const saved = savedPricesOf(prices, builtIn, savedRow);
  return new Set(
    PRICE_FIELDS.filter((field) => {
      const term = termOf(field, saved, builtIn);
      return term.source !== "input price" && isCharged(term.price);
    }),
  );
};
