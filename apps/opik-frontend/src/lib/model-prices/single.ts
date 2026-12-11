import type {
  BuiltInPrice,
  ModelPriceKind,
  ModelPriceList,
  ModelPriceProblem,
  ModelPriceReplace,
  ModelPriceRow,
  PriceField,
} from "./types";
import { CACHE_FIELDS, PRICE_FIELDS } from "./types";
import { perMillionToPerToken } from "./litellm";
import {
  canonicalPrice,
  identityOf,
  isPriceEdited,
  inheritedPrice,
  isSameRow,
  priceKeyOf,
  toEditableRow,
} from "./rows";
import { effectivePrices } from "./catalog";
import { PRICE_LABELS, rowLabel } from "./describe";
import { MAX_PRICE_PER_MILLION, MAX_ROWS } from "./validation";

export interface SingleSave {
  request: ModelPriceReplace;
  index: number;
}

export const replaceOne = (
  list: ModelPriceList,
  original: ModelPriceRow | undefined,
  next: ModelPriceRow | undefined,
): SingleSave => {
  const originalIdentity = original ? identityOf(original) : undefined;
  const rows: ModelPriceRow[] = [];
  let index = -1;
  list.rows.forEach((row) => {
    if (identityOf(row) !== originalIdentity) {
      rows.push(toEditableRow(row));
    } else if (next) {
      index = rows.length;
      rows.push(toEditableRow(next));
    }
  });
  if (next && index < 0) {
    index = rows.length;
    rows.push(toEditableRow(next));
  }
  return { request: { rows, expected_version: list.version }, index };
};

export interface DrawerValues {
  kind: ModelPriceKind;
  aliasModel: string;
  aliasProvider: string;
  note: string;
  prices: Partial<Record<PriceField, string>>;
}

export const drawerValuesOf = (
  row: ModelPriceRow | undefined,
  builtIn: BuiltInPrice | undefined,
): DrawerValues => ({
  kind: row?.kind ?? "fixed",
  aliasModel: row?.alias_of?.model ?? "",
  aliasProvider: row?.alias_of?.provider ?? "",
  note: row?.note ?? "",
  prices: effectivePrices(builtIn, row),
});

export const isSameSavedRow = (
  left: ModelPriceRow | undefined,
  right: ModelPriceRow | undefined,
) => (left && right ? isSameRow(left, right) : left === right);

const sameText = (left: string, right: string) => left.trim() === right.trim();

// Three-way merge: a field the user edited since `base` keeps the user's value, every other field takes
// `theirs`. Sending the drawer's values as they were would silently revert someone else's save.
export const rebaseValues = (
  base: DrawerValues,
  mine: DrawerValues,
  theirs: DrawerValues,
): DrawerValues => {
  const prices: Partial<Record<PriceField, string>> = {};
  PRICE_FIELDS.forEach((field) => {
    const edited = isPriceEdited(base.prices[field], mine.prices[field]);
    const value = edited ? mine.prices[field] : theirs.prices[field];
    if (value !== undefined) {
      prices[field] = value;
    }
  });
  return {
    kind: mine.kind !== base.kind ? mine.kind : theirs.kind,
    aliasModel: sameText(mine.aliasModel, base.aliasModel)
      ? theirs.aliasModel
      : mine.aliasModel,
    aliasProvider: sameText(mine.aliasProvider, base.aliasProvider)
      ? theirs.aliasProvider
      : mine.aliasProvider,
    note: sameText(mine.note, base.note) ? theirs.note : mine.note,
    prices,
  };
};

export interface BatchSave {
  request: ModelPriceReplace;
  positions: number[];
  duplicates: string[];
}

export const upsertMany = (
  list: ModelPriceList,
  incoming: ModelPriceRow[],
): BatchSave => {
  // Matched by lookup key, as the backend matches them: "openai/gpt-4o" and
  // "gpt-4o" on openai price the same spans, so an uploaded spelling replaces
  // the saved one instead of becoming a second row the backend refuses.
  const byKey = new Map<string, ModelPriceRow>();
  list.rows.forEach((row) => byKey.set(priceKeyOf(row), row));
  const uploaded = new Map<string, ModelPriceRow>();
  const duplicated = new Map<string, string>();
  incoming.forEach((row) => {
    const key = priceKeyOf(row);
    const first = uploaded.get(key);
    if (first) {
      duplicated.set(
        key,
        identityOf(first) === identityOf(row)
          ? `${rowLabel(row)} appears more than once. Keep one row per model and provider.`
          : `${rowLabel(row)} prices the same spans as ${rowLabel(first)}. Keep one of them.`,
      );
      return;
    }
    const saved = byKey.get(key);
    byKey.set(key, saved ? { ...saved, ...row } : row);
    uploaded.set(key, row);
  });
  const keys = Array.from(byKey.keys());
  return {
    request: {
      rows: Array.from(byKey.values()).map(toEditableRow),
      expected_version: list.version,
    },
    positions: keys
      .map((key, position) => (uploaded.has(key) ? position : -1))
      .filter((position) => position >= 0),
    duplicates: Array.from(duplicated.values()),
  };
};

export const describeRowLimit = (
  list: ModelPriceList,
  request: ModelPriceReplace,
): string | undefined => {
  const total = request.rows.length;
  if (total <= MAX_ROWS) return undefined;
  const format = (count: number) => count.toLocaleString("en-US");
  return `The price list can hold at most ${format(
    MAX_ROWS,
  )} models. With this update it would have ${format(total)}: ${format(
    list.rows.length,
  )} saved now and ${format(total - list.rows.length)} new.`;
};

export const problemsForRows = (
  problems: ModelPriceProblem[],
  positions: number[],
): ModelPriceProblem[] => {
  const wanted = new Set(positions);
  return problems.filter(
    (problem) =>
      problem.row === null ||
      problem.row === undefined ||
      wanted.has(problem.row),
  );
};

export const describePerToken = (
  value: string | undefined,
  inheritedValue: string | undefined,
  inheritedFrom = "built-in",
): string => {
  const own = perMillionToPerToken(value);
  if (own) return `= ${own} / tok`;
  if (value?.trim()) return "";
  const fallback = perMillionToPerToken(inheritedValue);
  return fallback ? `= ${fallback} / tok (${inheritedFrom})` : "= no price";
};

type DrawerLine = { field: PriceField; value: string; edited?: boolean };

// A cache box filled from the built-in price, and not edited since, keeps
// showing what the row inherits: 0 once input is free. Otherwise typing a free
// input left the built-in cache price in the box, and the save sent it as the
// row's own price.
export const followInheritedCache = <Line extends DrawerLine>(
  lines: Line[],
  builtIn: BuiltInPrice | undefined,
  saved?: ModelPriceRow,
): Line[] => {
  const input = lines.find((line) => line.field === "input_price")?.value;
  return lines.map((line) => {
    if (
      line.edited ||
      !line.value.trim() ||
      !CACHE_FIELDS.includes(line.field) ||
      canonicalPrice(saved?.[line.field])
    ) {
      return line;
    }
    const inherited = inheritedPrice(
      builtIn,
      { input_price: input },
      line.field,
    );
    return inherited && inherited !== line.value
      ? { ...line, value: inherited }
      : line;
  });
};

// A price is left out when it equals what the row would inherit anyway (the
// built-in price, or 0 for a cache price when input is free), unless the
// saved row already sets it to that value.
export const overrideFields = (
  builtIn: BuiltInPrice | undefined,
  values: Partial<Record<PriceField, string>>,
  saved?: ModelPriceRow,
): Partial<Record<PriceField, string>> => {
  const fields: Partial<Record<PriceField, string>> = {};
  // PRICE_FIELDS lists input before the cache prices, so a cache price is
  // compared once it is known whether input is free.
  PRICE_FIELDS.forEach((field) => {
    const value = canonicalPrice(values[field]);
    if (
      value &&
      (value === canonicalPrice(saved?.[field]) ||
        value !== canonicalPrice(inheritedPrice(builtIn, fields, field)))
    ) {
      fields[field] = value;
    }
  });
  return fields;
};

const isForRow = (problem: ModelPriceProblem, index: number) =>
  problem.row === index || problem.row === null || problem.row === undefined;

export const problemsForRow = (
  problems: ModelPriceProblem[],
  index: number,
): ModelPriceProblem[] =>
  problems.filter((problem) => isForRow(problem, index));

// Changing one row can break another, like deleting the model an alias prices like, and the backend reports
// that on the other row. Such an error still blocks the save, so it is kept, named after its row.
export const errorsForRow = (
  errors: ModelPriceProblem[],
  index: number,
  rows: ModelPriceRow[],
): ModelPriceProblem[] =>
  errors.map((error) => {
    if (isForRow(error, index)) return error;
    const row = typeof error.row === "number" ? rows[error.row] : undefined;
    return {
      ...error,
      row: null,
      field: null,
      message: row ? `${rowLabel(row)}: ${error.message}` : error.message,
    };
  });

const NOT_BLOCKING_FOR_CUSTOM_PRICES = new Set([
  "provider_unpriced",
  "no_base",
]);

// Says which spans a row prices ("saved as X" on older backends). It comes on
// every save of a name with a "/", so asking to confirm it would never stop.
const INFORMATIONAL = new Set(["name_normalized"]);

export const isInformational = (warning: ModelPriceProblem) =>
  INFORMATIONAL.has(warning.code);

export const blockingWarnings = (
  warnings: ModelPriceProblem[],
  isCustomPrice: boolean,
): ModelPriceProblem[] =>
  warnings.filter(
    (warning) =>
      !isInformational(warning) &&
      !(isCustomPrice && NOT_BLOCKING_FOR_CUSTOM_PRICES.has(warning.code)),
  );

const OUT_OF_RANGE = /^(\S+) per 1M tokens is far from the built-in ([^:\s]+)/;
const PER_TOKEN_HINT = "Prices in the file are per token.";

const priceFieldOf = (field?: string | null): PriceField | undefined =>
  PRICE_FIELDS.find((name) => name === field);

const describeFieldProblem = (
  problem: ModelPriceProblem,
  field: PriceField,
): string => {
  const label = `${PRICE_LABELS[field]} price`;
  if (problem.code === "price_too_high") {
    return `${label} is over $${MAX_PRICE_PER_MILLION.toLocaleString(
      "en-US",
    )} per 1M tokens. ${PER_TOKEN_HINT}`;
  }
  if (problem.code === "price_out_of_range") {
    const match = OUT_OF_RANGE.exec(problem.message);
    const detail = match
      ? `$${match[1]} per 1M tokens is far from the built-in $${match[2]}`
      : "is far from the built-in price";
    return `${label} ${detail}. ${PER_TOKEN_HINT}`;
  }
  return problem.message.startsWith(field)
    ? `${label}${problem.message.slice(field.length)}`
    : `${label}: ${problem.message}`;
};

export const describeBatchProblem = (
  problem: ModelPriceProblem,
  rows: ModelPriceRow[],
): string => {
  const row = typeof problem.row === "number" ? rows[problem.row] : undefined;
  const field = priceFieldOf(problem.field);
  const message = field
    ? describeFieldProblem(problem, field)
    : problem.message;
  return row ? `${rowLabel(row)}: ${message}` : message;
};

const joinWords = (words: string[]) =>
  words.length > 1
    ? `${words.slice(0, -1).join(", ")} and ${words[words.length - 1]}`
    : words.join("");

const describeNoBase = (row: ModelPriceRow): string | undefined => {
  const unset = (["input_price", "output_price"] as PriceField[]).filter(
    (field) => !canonicalPrice(row[field]),
  );
  const hasInput = !unset.includes("input_price");
  const uncachedPrice = CACHE_FIELDS.some(
    (field) => !canonicalPrice(row[field]),
  );
  const parts: string[] = [];
  if (unset.length) {
    const tokens = joinWords(
      unset.map((field) => PRICE_LABELS[field].toLowerCase()),
    );
    parts.push(
      `${tokens} tokens bill nothing until you set ${unset.length > 1 ? "their prices" : "a price"}`,
    );
  }
  if (hasInput && uncachedPrice) {
    parts.push("cached tokens without a price bill at the input price");
  }
  return parts.length
    ? `Opik has no built-in price for this model, so ${parts.join(", and ")}.`
    : undefined;
};

const describeSavedWarning = (
  warning: ModelPriceProblem,
  row: ModelPriceRow,
): string | undefined => {
  if (warning.code === "no_base") return describeNoBase(row);
  if (warning.code === "provider_unpriced" && row.provider) {
    return `Opik has no built-in prices for ${row.provider}, so only your organization's prices apply to its spans.`;
  }
  return warning.message;
};

// What a save went through with but still changes what spans cost: said after the save, as nothing asked first.
export const savedRowNote = (
  warnings: ModelPriceProblem[],
  row: ModelPriceRow | undefined,
  isCustomPrice: boolean,
): string | undefined => {
  if (!row) return undefined;
  const shown = new Set(blockingWarnings(warnings, isCustomPrice));
  const notes = warnings
    .filter((warning) => !shown.has(warning))
    .map((warning) =>
      isInformational(warning)
        ? warning.message
        : describeSavedWarning(warning, row),
    )
    .filter((note): note is string => Boolean(note));
  return notes.length ? notes.join(" ") : undefined;
};
