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

const TERM_LABELS: Record<PriceField, { sub: string; tokens: string }> = {
  input_price: { sub: "in", tokens: "input tokens, not cached" },
  output_price: { sub: "out", tokens: "output tokens" },
  cache_read_price: { sub: "cr", tokens: "cache read tokens" },
  cache_write_price: { sub: "cw", tokens: "cache write tokens" },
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

const rateTermsOf = (rates: FormulaRate[]) =>
  rates
    .filter(({ rate }) => isDecimal(canonicalPrice(rate)))
    .map(({ field, rate }, index) => ({
      field,
      sub: String(index + 1),
      rate: canonicalPrice(rate),
    }));

const PriceFormula: React.FC<PriceFormulaProps> = ({
  prices,
  builtIn,
  savedRow,
  rates = [],
}) => {
  const saved = builtIn ? overrideFields(builtIn, prices, savedRow) : prices;
  const terms = PRICE_FIELDS.map((field) => ({
    field,
    ...TERM_LABELS[field],
    ...termOf(field, saved, builtIn),
  }));
  const rateTerms = rateTermsOf(rates);

  return (
    <ExpandableHint
      label="How the cost is calculated"
      icon={<Lightbulb className="size-3.5 shrink-0" />}
      contentTestId="price-formula"
    >
      <math display="block" className="text-sm text-foreground">
        <mrow>
          <mtext>cost</mtext>
          <mo>=</mo>
          <mfrac>
            <mrow>
              {terms.map(({ sub, price }, index) => (
                <React.Fragment key={sub}>
                  {index > 0 && <mo>+</mo>}
                  <Variable letter="T" sub={sub} />
                  <mo>·</mo>
                  <mn>{price ? formatPrice(price) : "$0"}</mn>
                </React.Fragment>
              ))}
            </mrow>
            <mn>1,000,000</mn>
          </mfrac>
          {rateTerms.map(({ field, sub, rate }) => {
            const product = (
              <>
                <Variable letter="N" sub={sub} />
                <mo>·</mo>
                <mn>{formatExactPrice(rate)}</mn>
              </>
            );
            return (
              <React.Fragment key={field.field_key}>
                <mo>+</mo>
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
      <div className="grid grid-cols-[auto_1fr] items-baseline gap-x-3 gap-y-1">
        {terms.map(({ field, sub, tokens, source }) => (
          <React.Fragment key={field}>
            <math className="text-foreground">
              <Variable letter="T" sub={sub} />
            </math>
            <span>
              {tokens}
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
              {`${field.label} (${field.field_key}) · ${
                field.built_in
                  ? "instead of Opik's built-in price"
                  : "added on top of the token cost"
              }`}
            </span>
          </React.Fragment>
        ))}
      </div>
    </ExpandableHint>
  );
};

export default PriceFormula;
