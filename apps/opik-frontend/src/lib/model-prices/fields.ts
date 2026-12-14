import type {
  ModelPriceFieldDef,
  ModelPriceList,
  ModelPriceProblem,
  ModelPriceRate,
  ModelPriceReplace,
  ModelPriceRow,
  PricedFieldCategory,
  PricedFieldUnit,
} from "./types";
import {
  canonicalPrice,
  isDecimal,
  isPriceEdited,
  toEditableRow,
} from "./rows";
import { shiftDecimalLeft } from "./litellm";
import { describeRatePer, unitName } from "./units";

// The backend's limits (PricedFieldChecks). It checks them again on save, so these only catch a mistake early.
export const MAX_FIELDS = 50;
export const MAX_RATES_PER_ROW = 20;
export const MAX_FIELD_KEY_LENGTH = 100;
export const MAX_LABEL_LENGTH = 100;
export const MAX_FIELD_NOTE_LENGTH = 500;
export const MAX_RATE_PER = 1_000_000_000;
export const MAX_RATE = 1_000_000;
export const MAX_RATE_DECIMALS = 10;
export const ORIGINAL_USAGE_PREFIX = "original_usage.";

const FIELD_KEY_PATTERN = /^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)*$/;
const NAMESPACES = ["gen_ai.usage.", "llm.token_count."];

// Common usage keys Opik already bills as tokens, in the backend's normalized form. A field on one would bill those
// tokens twice, so the backend refuses it. Not the full list: the backend's BilledKeys is, and its dry run refuses
// the rest (prompt, the 5m/1h cache writes, iterations.*).
const RESERVED_USAGE_KEYS = new Set([
  "input_tokens",
  "output_tokens",
  "prompt_tokens",
  "completion_tokens",
  "total_tokens",
  "total",
  "cache_creation_input_tokens",
  "cache_read_input_tokens",
  "cache_creation.input_tokens",
  "cache_read.input_tokens",
  "cache_creation_tokens",
  "cache_read_tokens",
  "cache_write_input_tokens",
  "cache_write_tokens",
  "cached_tokens",
  "cached_content_token_count",
  "candidates_token_count",
  "prompt_token_count",
  "thoughts_token_count",
  "tool_use_prompt_token_count",
  "total_token_count",
  "prompt_cache_hit_tokens",
  "prompt_cache_miss_tokens",
  "generation_token_count",
  "reasoning.output_tokens",
  "completion_tokens_details.audio_tokens",
  "completion_tokens_details.reasoning_tokens",
  "completion_tokens_details.text_tokens",
  "input_tokens_details.audio_tokens",
  "input_tokens_details.cached_tokens",
  "input_tokens_details.text_tokens",
  "output_tokens_details.audio_tokens",
  "output_tokens_details.reasoning_tokens",
  "output_tokens_details.text_tokens",
  "prompt_tokens_details.audio_tokens",
  "prompt_tokens_details.cache_creation_tokens",
  "prompt_tokens_details.cache_write_tokens",
  "prompt_tokens_details.cached_tokens",
  "prompt_tokens_details.text_tokens",
  "completion_details.audio",
  "completion_details.reasoning",
  "prompt_details.audio",
  "prompt_details.cache_read",
  "prompt_details.cache_write",
]);

export interface UsageKeyRead {
  key: string;
  source?: string;
}

// Built-in token fields are read from the provider's own usage keys, never from the field's key.
const BUILT_IN_READ_KEYS: Record<string, UsageKeyRead[]> = {
  audio_input_tokens: [
    {
      key: "prompt_tokens_details.audio_tokens",
      source: "OpenAI Chat Completions",
    },
    { key: "input_tokens_details.audio_tokens", source: "OpenAI Responses" },
  ],
  audio_output_tokens: [
    {
      key: "completion_tokens_details.audio_tokens",
      source: "OpenAI Chat Completions",
    },
    { key: "output_tokens_details.audio_tokens", source: "OpenAI Responses" },
  ],
  reasoning_tokens: [
    {
      key: "completion_tokens_details.reasoning_tokens",
      source: "OpenAI Chat Completions",
    },
    {
      key: "output_tokens_details.reasoning_tokens",
      source: "OpenAI Responses",
    },
    { key: "thoughtsTokenCount", source: "Gemini" },
  ],
};

export const usageKeysRead = (
  field: Pick<ModelPriceFieldDef, "field_key" | "built_in">,
): UsageKeyRead[] =>
  (field.built_in && BUILT_IN_READ_KEYS[field.field_key]) || [
    { key: field.field_key },
  ];

const text = (value?: string | null) => (value ?? "").trim();

const problem = (
  field: string | null,
  code: string,
  message: string,
): ModelPriceProblem => ({ row: null, field, code, message });

// What the backend saves for a key: "original_usage." dropped, as spans report usage under that prefix.
export const canonicalFieldKey = (key: string) => {
  const trimmed = key.trim();
  return trimmed.startsWith(ORIGINAL_USAGE_PREFIX)
    ? trimmed.slice(ORIGINAL_USAGE_PREFIX.length)
    : trimmed;
};

// Mirrors the backend usage parsers, so a reserved key is caught however it's spelled.
export const normalizeFieldKey = (key: string) => {
  const normalized = key
    .split(".")
    .map((segment) =>
      segment
        .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
        .replace(/-/g, "_")
        .toLowerCase(),
    )
    .join(".");
  const namespace = NAMESPACES.find(
    (prefix) =>
      normalized.startsWith(prefix) && normalized.length > prefix.length,
  );
  return namespace ? normalized.slice(namespace.length) : normalized;
};

export const fieldsOf = (
  list?: ModelPriceList | null,
): ModelPriceFieldDef[] => [
  ...(list?.built_in_fields ?? []).map((field) => ({
    ...field,
    built_in: true,
  })),
  ...[...(list?.fields ?? [])].sort((left, right) =>
    left.label.localeCompare(right.label),
  ),
];

export const fieldByKey = (fields: ModelPriceFieldDef[]) =>
  new Map(fields.map((field) => [field.field_key, field]));

// The replace request refuses ids and audit stamps.
export const toEditableField = (
  field: ModelPriceFieldDef,
): ModelPriceFieldDef => {
  const editable: ModelPriceFieldDef = {
    field_key: canonicalFieldKey(field.field_key),
    label: text(field.label),
    category: field.category,
    unit: field.unit,
    rate_per: field.rate_per,
  };
  const note = text(field.note);
  if (note) editable.note = note;
  return editable;
};

// Rows are sent with their rates, so the backend refuses removing a field a row still rates.
export const replaceFields = (
  list: ModelPriceList,
  fields: ModelPriceFieldDef[],
): ModelPriceReplace => ({
  rows: list.rows.map(toEditableRow),
  fields: fields.map(toEditableField),
  expected_version: list.version,
});

export const rowsRating = (rows: ModelPriceRow[], fieldKey: string) =>
  rows.filter(
    (row) =>
      row.kind !== "alias" &&
      (row.custom_rates ?? []).some((rate) => rate.field_key === fieldKey),
  );

export const validateFieldKey = (
  key: string,
  { forField }: { forField: boolean },
): ModelPriceProblem | undefined => {
  const canonical = canonicalFieldKey(key);
  if (!canonical) {
    return problem("field_key", "invalid_field_key", "Enter a usage key");
  }
  if (
    canonical.length > MAX_FIELD_KEY_LENGTH ||
    !FIELD_KEY_PATTERN.test(canonical)
  ) {
    return problem(
      "field_key",
      "invalid_field_key",
      `Up to ${MAX_FIELD_KEY_LENGTH} letters, digits and underscores, in parts joined by dots`,
    );
  }
  if (forField && RESERVED_USAGE_KEYS.has(normalizeFieldKey(canonical))) {
    return problem(
      "field_key",
      "reserved_key",
      "Opik already bills this key as tokens, so a field on it would bill them twice",
    );
  }
  return undefined;
};

const UNIT_WORDS: Record<string, PricedFieldUnit> = {
  request: "request",
  requests: "request",
  second: "second",
  seconds: "second",
  millisecond: "millisecond",
  milliseconds: "millisecond",
  ms: "millisecond",
  minute: "minute",
  minutes: "minute",
  character: "character",
  characters: "character",
  chars: "character",
  image: "image",
  images: "image",
  frame: "frame",
  frames: "frame",
  token: "token",
  tokens: "token",
};

const CATEGORY_OF_UNIT: Partial<Record<PricedFieldUnit, PricedFieldCategory>> =
  {
    image: "image",
    frame: "video",
    request: "request",
  };

const wordsOf = (key: string) =>
  (canonicalFieldKey(key).split(".").at(-1) ?? "")
    .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
    .toLowerCase()
    .split("_")
    .filter(Boolean);

export const unitOfKey = (key: string): PricedFieldUnit => {
  const words = wordsOf(key);
  // A count, like image_count, is counted in the word before it.
  const word = words.at(-1) === "count" ? words.at(-2) : words.at(-1);
  return UNIT_WORDS[word ?? ""] ?? "unit";
};

export const labelOfKey = (key: string) => {
  const words = wordsOf(key).join(" ");
  return words
    ? `${words[0].toUpperCase()}${words.slice(1)}`
    : canonicalFieldKey(key);
};

// A field typed into a model's prices is saved with that save, and the backend needs a label, category, unit and
// what its rates are quoted per, all read from the key. They can be changed later in Manage fields.
export const newFieldOf = (key: string): ModelPriceFieldDef => {
  const fieldKey = canonicalFieldKey(key);
  const words = wordsOf(fieldKey);
  const unit = unitOfKey(fieldKey);
  return {
    field_key: fieldKey,
    label: labelOfKey(fieldKey),
    category:
      CATEGORY_OF_UNIT[unit] ??
      (words.includes("video")
        ? "video"
        : words.includes("audio")
          ? "audio"
          : "other"),
    unit,
    rate_per: unit === "token" ? 1_000_000 : 1,
  };
};

// The backend refuses a field whose key differs from another's only by case, and one on a built-in key in any
// spelling, so a key typed that way means that field.
export const findField = (
  fields: ModelPriceFieldDef[],
  typed: string,
): ModelPriceFieldDef | undefined => {
  const key = canonicalFieldKey(typed);
  if (!key) return undefined;
  return fields.find((field) =>
    field.built_in
      ? normalizeFieldKey(field.field_key) === normalizeFieldKey(key)
      : field.field_key.toLowerCase() === key.toLowerCase(),
  );
};

export const describeFieldLimit = () =>
  `Your organization has ${MAX_FIELDS} fields of its own, the most allowed. Pick one of them, or remove one in Manage fields.`;

export const validateNewFieldKey = (
  key: string,
  ownFieldCount: number,
): ModelPriceProblem | undefined =>
  validateFieldKey(key, { forField: true }) ??
  (ownFieldCount >= MAX_FIELDS
    ? problem("field_key", "too_many_fields", describeFieldLimit())
    : undefined);

export const describeRateUnit = (
  field: Pick<ModelPriceFieldDef, "rate_per" | "unit">,
) => `/ ${describeRatePer(field.rate_per, field.unit)}`;

const perUnitRate = (rate: string, ratePer: number) => {
  const canonical = canonicalPrice(rate);
  if (!isDecimal(canonical) || canonical.startsWith("-")) return undefined;
  if (/^10*$/.test(String(ratePer))) {
    return shiftDecimalLeft(canonical, String(ratePer).length - 1);
  }
  return canonicalPrice(
    Number((Number(canonical) / ratePer).toPrecision(6)).toFixed(12),
  );
};

export const describePerUnit = (
  rate: string,
  field: Pick<ModelPriceFieldDef, "rate_per" | "unit">,
) => {
  const perUnit = perUnitRate(rate, field.rate_per);
  return perUnit ? `= $${perUnit} / ${unitName(field.unit, 1)}` : undefined;
};

export const validateField = (
  field: ModelPriceFieldDef,
  others: ModelPriceFieldDef[],
): ModelPriceProblem[] => {
  const problems: ModelPriceProblem[] = [];
  const add = (found?: ModelPriceProblem) => found && problems.push(found);
  const key = canonicalFieldKey(field.field_key);
  add(validateFieldKey(key, { forField: true }));
  const clash = others.find(
    (other) => canonicalFieldKey(other.field_key) === key,
  );
  if (key && clash) {
    add(
      problem(
        "field_key",
        clash.built_in ? "reserved_key" : "duplicate_field",
        clash.built_in
          ? "This is a built-in field: set its rate on a model without adding it"
          : "Another field already reads this key",
      ),
    );
  }
  const label = text(field.label);
  if (!label) add(problem("label", "missing_label", "Enter a name"));
  if (label.length > MAX_LABEL_LENGTH) {
    add(
      problem(
        "label",
        "label_too_long",
        `At most ${MAX_LABEL_LENGTH} characters`,
      ),
    );
  }
  if (
    !Number.isInteger(field.rate_per) ||
    field.rate_per < 1 ||
    field.rate_per > MAX_RATE_PER
  ) {
    add(
      problem(
        "rate_per",
        "invalid_rate_per",
        `A whole number from 1 to ${MAX_RATE_PER.toLocaleString("en-US")}`,
      ),
    );
  }
  if (text(field.note).length > MAX_FIELD_NOTE_LENGTH) {
    add(
      problem(
        "note",
        "note_too_long",
        `At most ${MAX_FIELD_NOTE_LENGTH} characters`,
      ),
    );
  }
  return problems;
};

export const validateRate = (
  value?: string | null,
): ModelPriceProblem | undefined => {
  const trimmed = text(value);
  if (!trimmed) return problem("rate", "missing_rate", "Enter a rate");
  if (!isDecimal(trimmed)) {
    return problem("rate", "not_a_number", "Type a plain number, like 0.01");
  }
  const canonical = canonicalPrice(trimmed);
  if (canonical.startsWith("-")) {
    return problem("rate", "negative_price", "Can't be negative");
  }
  if ((canonical.split(".")[1] ?? "").length > MAX_RATE_DECIMALS) {
    return problem(
      "rate",
      "too_many_decimals",
      `At most ${MAX_RATE_DECIMALS} decimals`,
    );
  }
  if (Number(canonical) > MAX_RATE) {
    return problem(
      "rate",
      "price_too_high",
      `At most ${MAX_RATE.toLocaleString("en-US")}`,
    );
  }
  return undefined;
};

// Keyed custom_rates[i], as the backend reports them.
export const validateRates = (
  rates: ModelPriceRate[],
  known: Map<string, ModelPriceFieldDef>,
): ModelPriceProblem[] => {
  const problems: ModelPriceProblem[] = [];
  if (rates.length > MAX_RATES_PER_ROW) {
    problems.push(
      problem(
        "custom_rates",
        "too_many_rates",
        `At most ${MAX_RATES_PER_ROW} custom rates`,
      ),
    );
  }
  const seen = new Set<string>();
  rates.forEach((rate, index) => {
    const path = `custom_rates[${index}]`;
    const key = canonicalFieldKey(rate.field_key);
    if (!key) {
      problems.push(problem(path, "missing_field", "Every price needs a name"));
    } else if (seen.has(key)) {
      problems.push(
        problem(path, "duplicate_rate", `"${key}" is listed twice`),
      );
    } else if (!known.has(key)) {
      problems.push(
        problem(path, "unknown_rate_field", "No field reads this key"),
      );
    }
    seen.add(key);
    const found = validateRate(rate.rate);
    const field = known.get(key);
    if (found) {
      problems.push({ ...found, field: path });
    } else if (Number(rate.rate) === 0) {
      // The backend refuses 0 only on audio and reasoning tokens, which it would bill as text at 0. Elsewhere a
      // model that doesn't charge for a field leaves its rate empty, so 0 is refused on every rate.
      problems.push(
        problem(
          path,
          "rate_not_positive",
          field?.built_in
            ? "Must be above 0. Leave it empty to use the built-in price"
            : "Must be above 0. Leave it empty if this model doesn't charge for it",
        ),
      );
    }
  });
  return problems;
};

export const describeBilling = (field: Pick<ModelPriceFieldDef, "built_in">) =>
  field.built_in
    ? "Opik's built-in price unless a model sets a rate"
    : "Added on top of the token cost";

const IN_USE_CODE = /(^|_)in_use(_|$)/;
const RATED_FIELD_CHANGED = "rated_field_changed";

// Refusals because models rate the field: the in-use family, including codes added after this screen, and a
// billing change on a rated field. Their messages quote request row numbers.
export const isFieldInUseProblem = (found: ModelPriceProblem) =>
  IN_USE_CODE.test(found.code) || found.code === RATED_FIELD_CHANGED;

export const countModels = (count: number) =>
  count === 1 ? "1 model" : `${count} models`;

export const describeFieldRate = (
  rate: string,
  field: Pick<ModelPriceFieldDef, "rate_per" | "unit">,
) =>
  `$${canonicalPrice(rate)} per ${describeRatePer(field.rate_per, field.unit)}`;

// For where the field's label and unit aren't at hand.
export const describeRawRate = (rate: ModelPriceRate) =>
  `${rate.field_key} ${canonicalPrice(rate.rate)}`;

export const describeRate = (
  rate: ModelPriceRate,
  fields: Map<string, ModelPriceFieldDef>,
) => {
  const field = fields.get(rate.field_key);
  return field
    ? `${field.label}: ${describeFieldRate(rate.rate, field)}`
    : `${rate.field_key}: ${canonicalPrice(rate.rate)}`;
};

export const describeRates = (
  rates: ModelPriceRate[] | null | undefined,
  fields: Map<string, ModelPriceFieldDef>,
) => (rates ?? []).map((rate) => describeRate(rate, fields));

// Merges someone else's save into rates being edited, by usage key, as rebaseValues does for prices. A rate you
// added, changed or removed keeps your change; every other key takes theirs, so a rate they added, changed or
// removed lands. Your rates keep their order, and rates only they have come after.
export const rebaseRates = <T extends ModelPriceRate>(
  base: ModelPriceRate[],
  mine: T[],
  theirs: ModelPriceRate[],
  fromTheirs: (rate: ModelPriceRate) => T,
): T[] => {
  const rateIn = (rates: ModelPriceRate[], key: string) =>
    rates.find((rate) => text(rate.field_key) === key)?.rate;
  const kept = mine.flatMap((rate) => {
    const key = text(rate.field_key);
    const was = rateIn(base, key);
    if (!key || was === undefined || isPriceEdited(was, rate.rate)) {
      return [rate];
    }
    const now = rateIn(theirs, key);
    return now === undefined ? [] : [{ ...rate, rate: now }];
  });
  const mineKeys = new Set(mine.map((rate) => text(rate.field_key)));
  const added = theirs
    .filter((rate) => {
      const key = text(rate.field_key);
      return !mineKeys.has(key) && rateIn(base, key) === undefined;
    })
    .map(fromTheirs);
  return [...kept, ...added];
};

const FIELD_PARTS: (keyof ModelPriceFieldDef)[] = [
  "label",
  "category",
  "unit",
  "rate_per",
  "note",
];

export const describeFieldChanges = (
  before: ModelPriceFieldDef,
  after: ModelPriceFieldDef,
): string[] => {
  const from = toEditableField(before);
  const to = toEditableField(after);
  const lines: string[] = [];
  FIELD_PARTS.forEach((part) => {
    if (from[part] === to[part]) return;
    if (part === "note") {
      lines.push("note changed");
    } else if (part === "rate_per") {
      lines.push(
        `quoted per ${describeRatePer(from.rate_per, from.unit)} → ${describeRatePer(to.rate_per, to.unit)}`,
      );
    } else {
      lines.push(`${part.replace("_", " ")} ${from[part]} → ${to[part]}`);
    }
  });
  return lines;
};

export const fieldLabel = (field: ModelPriceFieldDef) =>
  `field ${field.label} (${canonicalFieldKey(field.field_key)})`;
