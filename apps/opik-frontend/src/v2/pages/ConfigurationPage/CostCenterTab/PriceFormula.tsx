import React from "react";
import { Lightbulb } from "lucide-react";
import {
  BuiltInPrice,
  CACHE_FIELDS,
  ModelPriceFieldDef,
  ModelPriceRow,
  PRICE_FIELDS,
  PriceField,
  canonicalPrice,
  inheritedPrice,
  isDecimal,
  overrideFields,
} from "@/lib/model-prices";
import { formatExactPrice, formatPrice } from "@/shared/CostBreakdown/format";
import ExpandableHint from "./ExpandableHint";

const TERM_LABELS: Record<
  PriceField,
  { sub: string; tokens: string; excluded: string[] }
> = {
  input_price: { sub: "in", tokens: "input tokens", excluded: ["cached"] },
  output_price: { sub: "out", tokens: "output tokens", excluded: [] },
  cache_read_price: { sub: "cr", tokens: "cache read tokens", excluded: [] },
  cache_write_price: { sub: "cw", tokens: "cache write tokens", excluded: [] },
};

// A rate on one of these slices bills its tokens apart, so the backend takes them out of the text tokens they're
// part of.
const SLICES: Record<string, { field: PriceField; name: string }> = {
  audio_input_tokens: { field: "input_price", name: "audio" },
  audio_output_tokens: { field: "output_price", name: "audio" },
  reasoning_tokens: { field: "output_price", name: "reasoning" },
};

type Prices = Partial<Record<PriceField, string>>;

type Term = { price?: string; source?: string };

// Follows the backend's cost calculation on the row as it will be saved: a
// field left empty or at the built-in price keeps the built-in price (0 for a
// cache price when input is free), and a cache price that is set nowhere falls
// back to the input price.
const termOf = (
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

const Variable: React.FC<{ letter: string; sub: string }> = ({
  letter,
  sub,
}) => (
  <msub>
    <mi>{letter}</mi>
    <mtext>{sub}</mtext>
  </msub>
);

type FormulaRate = { field: ModelPriceFieldDef; rate: string };

type PriceFormulaProps = {
  prices: Prices;
  builtIn?: BuiltInPrice;
  savedRow?: ModelPriceRow;
  rates?: FormulaRate[];
};

const SOURCES: Record<string, string> = {
  "built-in": "built-in price",
  "free input": "$0 because input is free",
  "input price": "billed at the input price",
  "no price": "no price set",
};

const rateBillingOf = (field: ModelPriceFieldDef) => {
  if (!field.built_in) return "added on top of the token cost";
  return SLICES[field.field_key]
    ? "instead of Opik's built-in price, counted where the provider reports them on their own"
    : "instead of Opik's built-in price";
};

const isCharged = (price?: string) => Number(price) > 0;

const rateTermsOf = (rates: FormulaRate[]) =>
  rates
    .filter(({ rate }) => {
      const price = canonicalPrice(rate);
      return isDecimal(price) && isCharged(price);
    })
    .map(({ field, rate }, index) => ({
      field,
      sub: String(index + 1),
      rate: canonicalPrice(rate),
    }));

// The token prices a span of the model pays, as the formula reads them: its own or the built-in one, leaving out a
// cache price that only falls back to the input price.
export const chargedPriceFieldsOf = (
  prices: Prices,
  builtIn?: BuiltInPrice,
  savedRow?: ModelPriceRow,
) => {
  const saved = builtIn ? overrideFields(builtIn, prices, savedRow) : prices;
  return new Set(
    PRICE_FIELDS.filter((field) => {
      const term = termOf(field, saved, builtIn);
      return term.source !== "input price" && isCharged(term.price);
    }),
  );
};

const PriceFormula: React.FC<PriceFormulaProps> = ({
  prices,
  builtIn,
  savedRow,
  rates = [],
}) => {
  const saved = builtIn ? overrideFields(builtIn, prices, savedRow) : prices;
  const rateTerms = rateTermsOf(rates);
  const terms = PRICE_FIELDS.map((field) => {
    const { sub, tokens, excluded } = TERM_LABELS[field];
    const slicedOut = rateTerms.flatMap(({ field: rated, rate }) => {
      const slice = SLICES[rated.field_key];
      return slice?.field === field && Number(rate) > 0 ? [slice.name] : [];
    });
    const notCounted = [...excluded, ...slicedOut];
    return {
      field,
      sub,
      tokens: notCounted.length
        ? `${tokens}, not ${notCounted.join(" or ")}`
        : tokens,
      ...termOf(field, saved, builtIn),
    };
  }).filter(({ price }) => isCharged(price));

  return (
    <ExpandableHint
      label="How the cost is calculated"
      icon={<Lightbulb className="size-3.5 shrink-0" />}
      contentTestId="price-formula"
    >
      {/* A long formula, e.g. one term per custom rate, scrolls rather than running out of the box. */}
      <div className="comet-custom-scrollbar overflow-x-auto">
        <math
          display="block"
          className="w-max min-w-full text-sm text-foreground"
        >
          <mrow>
            <mtext>cost</mtext>
            <mo>=</mo>
            {terms.length > 0 && (
              <mfrac>
                <mrow>
                  {terms.map(({ sub, price }, index) => (
                    <React.Fragment key={sub}>
                      {index > 0 && <mo>+</mo>}
                      <Variable letter="T" sub={sub} />
                      <mo>·</mo>
                      <mn>{formatPrice(price)}</mn>
                    </React.Fragment>
                  ))}
                </mrow>
                <mn>1,000,000</mn>
              </mfrac>
            )}
            {!terms.length && !rateTerms.length && <mn>$0</mn>}
            {rateTerms.map(({ field, sub, rate }, index) => {
              const product = (
                <>
                  <Variable letter="N" sub={sub} />
                  <mo>·</mo>
                  <mn>{formatExactPrice(rate)}</mn>
                </>
              );
              return (
                <React.Fragment key={field.field_key}>
                  {(terms.length > 0 || index > 0) && <mo>+</mo>}
                  {field.rate_per === 1 ? (
                    product
                  ) : (
                    <mfrac>
                      <mrow>{product}</mrow>
                      <mn>{field.rate_per.toLocaleString("en-US")}</mn>
                    </mfrac>
                  )}
                </React.Fragment>
              );
            })}
          </mrow>
        </math>
      </div>
      <div className="grid grid-cols-[auto_1fr] items-baseline gap-x-3 gap-y-1">
        {terms.map(({ field, sub, tokens, source }) => (
          <React.Fragment key={field}>
            <math className="text-foreground">
              <Variable letter="T" sub={sub} />
            </math>
            <span>
              <span>{tokens}</span>
              {source && <span>{` · ${SOURCES[source]}`}</span>}
            </span>
          </React.Fragment>
        ))}
        {rateTerms.map(({ field, sub }) => (
          <React.Fragment key={field.field_key}>
            <math className="text-foreground">
              <Variable letter="N" sub={sub} />
            </math>
            <span>
              {`${field.label} (${field.field_key}) · ${rateBillingOf(field)}`}
            </span>
          </React.Fragment>
        ))}
      </div>
    </ExpandableHint>
  );
};

export default PriceFormula;
