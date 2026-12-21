import type {
  BuiltInPrice,
  ModelPriceFieldDef,
  ModelPriceRow,
  PriceField,
} from "./types";
import { CACHE_FIELDS, PRICE_FIELDS } from "./types";
import {
  canonicalPrice,
  isDecimal,
  priceKeyOf,
  shiftDecimalLeft,
} from "./rows";
import { MAX_DECIMALS } from "./validation";
import {
  CUSTOM_RATES_KEY,
  CUSTOM_RATE_UNITS_KEY,
  RatedUpload,
  SKIPPED_RATES_NOTE,
  UploadedRate,
  describeUnitWithoutRate,
  readUploadedRates,
  readUploadedUnits,
  resolveUploadedRates,
} from "./uploadRates";
import { findField } from "./fields";

export const LITELLM_KEYS: Record<PriceField, string> = {
  input_price: "input_cost_per_token",
  output_price: "output_cost_per_token",
  cache_read_price: "cache_read_input_token_cost",
  cache_write_price: "cache_creation_input_token_cost",
};

// LiteLLM's own keys for what Opik prices with a built-in field. Their values are per one unit, like its token prices.
export const LITELLM_RATE_KEYS: Record<string, string> = {
  input_cost_per_character: "input_characters",
  output_cost_per_second: "video_duration_seconds",
  output_cost_per_video_per_second: "video_duration_seconds",
  input_cost_per_audio_token: "audio_input_tokens",
  output_cost_per_audio_token: "audio_output_tokens",
  output_cost_per_reasoning_token: "reasoning_tokens",
};

const IMPORTED_COST_KEYS = new Set([
  ...Object.values(LITELLM_KEYS),
  ...Object.keys(LITELLM_RATE_KEYS),
]);

const isRateKey = (key: string) =>
  Object.prototype.hasOwnProperty.call(LITELLM_RATE_KEYS, key);

// LiteLLM also prices transcription by the second and some chat models by the character, so these keys are read only
// on the kind of model whose field they set. A file without a mode is taken at its word.
const RATE_KEY_MODES: Record<string, string> = {
  input_cost_per_character: "audio_speech",
  output_cost_per_second: "video_generation",
};

const readsRateKey = (key: string, mode: unknown) =>
  isRateKey(key) &&
  (mode === undefined ||
    mode === null ||
    !Object.prototype.hasOwnProperty.call(RATE_KEY_MODES, key) ||
    RATE_KEY_MODES[key] === mode);

// LiteLLM names every price it has with "cost" in the key, so a key like that the reader doesn't take is a price lost.
const isUnimportedCostKey = (key: string) =>
  key.includes("cost") && !IMPORTED_COST_KEYS.has(key);

const joinAnd = (words: string[]) =>
  words.length > 1
    ? `${words.slice(0, -1).join(", ")} and ${words[words.length - 1]}`
    : words.join("");

const describeUnimported = (model: string, key: string) =>
  `${model}: ${key} isn't imported; Opik can't price it from a LiteLLM file.`;

const describeOnlyUnimported = (model: string, keys: string[]) =>
  `${model}: Opik can't price ${joinAnd(keys)} from a LiteLLM file, and the model has no other price.`;

// Float math turns 3e-6 * 1e6 into 2.9999999999999996, so round to 12 significant digits first.
export const perTokenToPerMillion = (perToken: number, decimals = 12): string =>
  canonicalPrice(Number((perToken * 1e6).toPrecision(12)).toFixed(decimals));

export const perMillionToPerToken = (perMillion?: string | null): string => {
  const canonical = canonicalPrice(perMillion);
  if (!canonical || !isDecimal(canonical) || canonical.startsWith("-")) {
    return "";
  }
  return shiftDecimalLeft(canonical, 6);
};

// No model bills less than a tenth of a cent per 1M tokens, while a per-token
// price ($0.000002) always falls below it, so such a value was almost surely
// typed in the wrong unit. Zero stays a valid free price.
const LOWEST_PER_MILLION_PRICE = 0.001;

export const looksPerToken = (value?: string | null): boolean => {
  const canonical = canonicalPrice(value);
  if (!canonical || !isDecimal(canonical)) {
    return false;
  }
  const price = Number(canonical);
  return price > 0 && price < LOWEST_PER_MILLION_PRICE;
};

// The backend's price_out_of_range warning fires past ten times above or below
// the built-in price.
const NEAR_PRICE_FACTOR = 10;

const positiveNumberOf = (value?: string | null) => {
  const canonical = canonicalPrice(value);
  return isDecimal(canonical) && Number(canonical) > 0
    ? Number(canonical)
    : undefined;
};

export const isNearPrice = (
  price?: string | null,
  reference?: string | null,
): boolean => {
  const value = positiveNumberOf(price);
  const base = positiveNumberOf(reference);
  return (
    value !== undefined &&
    base !== undefined &&
    value <= base * NEAR_PRICE_FACTOR &&
    value * NEAR_PRICE_FACTOR >= base
  );
};

type JsonObject = Record<string, unknown>;

const isObject = (value: unknown): value is JsonObject =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const priceOf = (entry: JsonObject, field: PriceField) => {
  const value = entry[LITELLM_KEYS[field]];
  return typeof value === "number" && Number.isFinite(value) && value >= 0
    ? perTokenToPerMillion(value)
    : undefined;
};

const SAMPLE_SPEC = "sample_spec";

const providerOf = (entry: JsonObject) =>
  typeof entry.litellm_provider === "string" ? entry.litellm_provider : "";

const isTokenPriced = (entry: JsonObject) =>
  priceOf(entry, "input_price") !== undefined ||
  priceOf(entry, "output_price") !== undefined;

const hasTokenPrices = (entry: JsonObject) =>
  PRICE_FIELDS.some((field) => {
    const value = entry[LITELLM_KEYS[field]];
    return typeof value === "number" && value > 0;
  });

// The backend files a price under the name after its first "/" and the
// provider, and never loads a row without a provider or a Bedrock name with a
// "/" (old region-scoped rows), so those price no span.
const backendKeyOf = (model: string, entry: JsonObject) => {
  const provider = providerOf(entry);
  if (!provider.trim() || (provider === "bedrock" && model.includes("/"))) {
    return undefined;
  }
  return `${model.slice(model.indexOf("/") + 1)}/${provider}`;
};

const toBuiltInPrice = (model: string, entry: JsonObject): BuiltInPrice => {
  const price: BuiltInPrice = { model, provider: providerOf(entry) };
  if (typeof entry.mode === "string") {
    price.mode = entry.mode;
  }
  PRICE_FIELDS.forEach((field) => {
    const value = priceOf(entry, field);
    // The backend bills cached tokens at the input price when the cache price
    // isn't above 0, so a built-in cache price of 0 means no cache price.
    if (
      value !== undefined &&
      !(CACHE_FIELDS.includes(field) && value === "0")
    ) {
      price[field] = value;
    }
  });
  return price;
};

// Merged the way the backend's ModelPriceTable merges its files, so a row
// shows what its spans are charged: a later file replaces a model of the same
// name, and every name under one key gets the price that key settled on.
export const parseBuiltInPrices = (...files: unknown[]): BuiltInPrice[] => {
  const entries = new Map<string, JsonObject>();
  files.forEach((file) => {
    if (!isObject(file)) {
      return;
    }
    Object.entries(file).forEach(([model, entry]) => {
      if (isObject(entry) && model !== SAMPLE_SPEC) {
        entries.set(model, entry);
      }
    });
  });
  const settled = new Map<string, JsonObject>();
  entries.forEach((entry, model) => {
    const key = backendKeyOf(model, entry);
    if (!key) {
      return;
    }
    const kept = settled.get(key);
    // Per-image rows such as 1024-x-1024/gpt-image-1.5 share their model's
    // key, and the backend never lets one replace a row with token prices.
    if (!kept || !hasTokenPrices(kept) || hasTokenPrices(entry)) {
      settled.set(key, entry);
    }
  });
  const prices: BuiltInPrice[] = [];
  entries.forEach((entry, model) => {
    const key = backendKeyOf(model, entry);
    const charged = key ? settled.get(key) : undefined;
    if (charged && isTokenPriced(entry) && isTokenPriced(charged)) {
      prices.push(toBuiltInPrice(model, charged));
    }
  });
  return prices;
};

export interface LiteLlmUpload {
  rows: ModelPriceRow[];
  errors: string[];
  notes?: string[];
  // Shown with the preview's warnings, to check before saving.
  warnings?: string[];
  // Fields the file's custom rates need that the organization doesn't have yet, saved with the rows.
  newFields?: ModelPriceFieldDef[];
}

const describeZeroCachePrices = (count: number) =>
  `Left out ${count} cache ${
    count === 1 ? "price" : "prices"
  } of 0. Opik reads a cache price of 0 as no cache price, so those cached tokens use the built-in cache price, or the input price when there is none.`;

const describeZeroRates = (count: number, keys: Set<string>) =>
  `Left out ${count} ${count === 1 ? "rate" : "rates"} of 0 (${[...keys].join(
    ", ",
  )}). Opik saves no rate of 0, so that usage bills as if the file had no rate for it.`;

// Two keys of one model that set the same rate would leave the backend to pick one, so both are named instead.
const rateClashesOf = (
  model: string,
  own: UploadedRate[],
  custom: UploadedRate[],
  fields: ModelPriceFieldDef[],
): string[] => {
  const sources = new Map<string, string[]>();
  const add = (fieldKey: string, source: string) => {
    const key = (
      findField(fields, fieldKey)?.field_key ?? fieldKey
    ).toLowerCase();
    sources.set(key, [...(sources.get(key) ?? []), source]);
  };
  own.forEach((rate) => add(LITELLM_RATE_KEYS[rate.field_key], rate.field_key));
  custom.forEach((rate) =>
    add(rate.field_key, `${CUSTOM_RATES_KEY}.${rate.field_key.trim()}`),
  );
  return Array.from(sources.entries())
    .filter(
      ([, named]) =>
        named.length > 1 && named.some((source) => isRateKey(source)),
    )
    .map(
      ([key, named]) =>
        `${model}: ${joinAnd(named)} both set ${
          findField(fields, key)?.field_key ?? key
        }. Keep one.`,
    );
};

// JSON.parse keeps only the last of two models with the same name, so the
// entries are read from the text: a model listed twice is then refused like a
// repeated CSV row instead of silently losing its first price.
const entriesOf = (json: string): [string, unknown][] => {
  const entries: [string, unknown][] = [];
  let depth = 0;
  let key: string | undefined;
  let valueStart = 0;
  for (let i = 0; i < json.length; i += 1) {
    const char = json[i];
    if (char === '"') {
      const start = i;
      i += 1;
      while (json[i] !== '"') {
        i += json[i] === "\\" ? 2 : 1;
      }
      if (depth === 1 && key === undefined) {
        key = JSON.parse(json.slice(start, i + 1));
      }
    } else if (char === ":" && depth === 1) {
      valueStart = i + 1;
    } else if (char === "{" || char === "[") {
      depth += 1;
    } else if (
      (char === "," || char === "}") &&
      depth === 1 &&
      key !== undefined
    ) {
      entries.push([key, JSON.parse(json.slice(valueStart, i))]);
      key = undefined;
    }
    if (char === "}" || char === "]") {
      depth -= 1;
    }
  }
  return entries;
};

// savedRows are the organization's rows, whose rates a model that sets only LiteLLM's own rate keys keeps.
export const parseLiteLlmUpload = (
  text: string,
  fields?: ModelPriceFieldDef[],
  savedRows: ModelPriceRow[] = [],
): LiteLlmUpload => {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch (error) {
    return {
      rows: [],
      errors: ["This isn't valid JSON. Check for a missing comma or quote."],
    };
  }
  if (!isObject(parsed)) {
    return {
      rows: [],
      errors: [
        'Expected an object of models, like { "gpt-5": { "input_cost_per_token": 0.000001 } }.',
      ],
    };
  }
  const savedRatesOf = (row: ModelPriceRow) =>
    savedRows.find((saved) => priceKeyOf(saved) === priceKeyOf(row))
      ?.custom_rates ?? [];
  const rows: ModelPriceRow[] = [];
  const errors: string[] = [];
  const warnings: string[] = [];
  const rated: RatedUpload[] = [];
  let zeroCachePrices = 0;
  let zeroRates = 0;
  const zeroRateKeys = new Set<string>();
  let skippedRates = false;
  entriesOf(text).forEach(([model, entry]) => {
    if (!isObject(entry)) {
      errors.push(`${model}: expected an object of prices.`);
      return;
    }
    const row: ModelPriceRow = {
      model: model.trim(),
      provider:
        typeof entry.litellm_provider === "string"
          ? entry.litellm_provider.trim()
          : "",
      kind: "fixed",
    };
    let priced = false;
    PRICE_FIELDS.forEach((field) => {
      const value = entry[LITELLM_KEYS[field]];
      if (value === undefined || value === null) {
        return;
      }
      if (typeof value !== "number" || !Number.isFinite(value) || value < 0) {
        errors.push(
          `${model}: ${LITELLM_KEYS[field]} must be a number of dollars per token, 0 or more.`,
        );
        return;
      }
      // A price is saved with at most 10 decimals per 1M tokens, so a longer conversion is rounded to fit.
      const price = perTokenToPerMillion(value, MAX_DECIMALS);
      // The backend refuses a cache price of 0 and reads a built-in one as no cache price, as toBuiltInPrice does.
      // null, not left out, so the upload also clears a cache price the saved row has.
      if (CACHE_FIELDS.includes(field) && price === "0") {
        row[field] = null;
        zeroCachePrices += 1;
        return;
      }
      row[field] = price;
      priced = true;
    });
    if (typeof entry.note === "string" && entry.note.trim()) {
      row.note = entry.note.trim();
    }
    const presentKeys = Object.keys(entry).filter(
      (key) => entry[key] !== undefined && entry[key] !== null,
    );
    const readKeys = presentKeys.filter((key) => readsRateKey(key, entry.mode));
    const unimported = presentKeys.filter(
      (key) =>
        isUnimportedCostKey(key) || (isRateKey(key) && !readKeys.includes(key)),
    );
    // LiteLLM's data sets many of them to 0, which the backend refuses as a new rate, so they're left out like a cache
    // price of 0. A 0 says the model doesn't charge for it, so it still clears a rate saved for it.
    const zeroKeys = readKeys.filter((key) => entry[key] === 0);
    const zeroFieldKeys = new Set(
      zeroKeys.map((key) => LITELLM_RATE_KEYS[key].toLowerCase()),
    );
    if (fields) {
      zeroRates += zeroKeys.length;
      zeroKeys.forEach((key) => zeroRateKeys.add(key));
    }
    // Read with the custom rates, under LiteLLM's key so a problem names what the file says.
    const ownRates = Object.fromEntries(
      readKeys
        .filter((key) => !zeroKeys.includes(key))
        .map((key) => [key, entry[key]]),
    );
    const hasOwnRates = Object.keys(ownRates).length > 0;
    const clearsSavedRate =
      Boolean(fields) &&
      savedRatesOf(row).some((rate) =>
        zeroFieldKeys.has(rate.field_key.toLowerCase()),
      );
    // A model left without custom_rates, or LiteLLM's keys for them, keeps its saved rates.
    const fileUnits = entry[CUSTOM_RATE_UNITS_KEY];
    const hasFileRates =
      entry[CUSTOM_RATES_KEY] !== undefined || hasOwnRates || clearsSavedRate;
    if (hasFileRates || fileUnits !== undefined) {
      const own = readUploadedRates(ownRates, true);
      const read = readUploadedRates(entry[CUSTOM_RATES_KEY], true);
      const units = readUploadedUnits(fileUnits);
      const readErrors = [...own.errors, ...read.errors, ...units.errors];
      if (!fields) {
        skippedRates ||=
          own.rates.length > 0 ||
          read.rates.length > 0 ||
          units.units.length > 0 ||
          readErrors.length > 0;
      } else if (readErrors.length) {
        readErrors.forEach((error) => errors.push(`${model}: ${error}.`));
        return;
      } else if (!hasFileRates) {
        units.units.forEach((unit) =>
          errors.push(describeUnitWithoutRate(model, unit.field_key)),
        );
        if (units.units.length) return;
      } else {
        const clashes = rateClashesOf(model, own.rates, read.rates, fields);
        if (clashes.length) {
          errors.push(...clashes);
          return;
        }
        const ownMapped = own.rates.map((rate) => ({
          ...rate,
          field_key: LITELLM_RATE_KEYS[rate.field_key],
        }));
        const setKeys = new Set([
          ...ownMapped.map((rate) => rate.field_key.toLowerCase()),
          ...zeroFieldKeys,
        ]);
        const kept =
          entry[CUSTOM_RATES_KEY] === undefined
            ? savedRatesOf(row).filter(
                (rate) => !setKeys.has(rate.field_key.toLowerCase()),
              )
            : [];
        const rates = [
          ...ownMapped,
          ...read.rates,
          ...kept.map((rate) => ({
            field_key: rate.field_key,
            rate: canonicalPrice(rate.rate),
          })),
        ];
        rated.push({
          row,
          where: model,
          rates,
          units: [...read.units, ...units.units],
        });
        priced ||= rates.length > 0;
      }
    }
    if (priced) {
      rows.push(row);
      unimported.forEach((key) =>
        warnings.push(describeUnimported(model, key)),
      );
    } else if (unimported.length) {
      errors.push(describeOnlyUnimported(model, unimported));
    } else {
      errors.push(`${model}: no price fields found.`);
    }
  });
  const resolved = fields
    ? resolveUploadedRates(
        rated.filter(({ row }) => rows.includes(row)),
        fields,
      )
    : undefined;
  return {
    rows,
    errors: [...errors, ...(resolved?.errors ?? [])],
    notes: [
      ...(zeroCachePrices ? [describeZeroCachePrices(zeroCachePrices)] : []),
      ...(zeroRates ? [describeZeroRates(zeroRates, zeroRateKeys)] : []),
      ...(skippedRates ? [SKIPPED_RATES_NOTE] : []),
    ],
    warnings,
    newFields: resolved?.newFields ?? [],
  };
};
