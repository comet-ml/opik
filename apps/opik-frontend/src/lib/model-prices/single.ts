import type {
  BuiltInPrice,
  ModelPriceFieldDef,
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
import { findField } from "./fields";
import { describeRatePer } from "./units";
import { describeQuotedRate } from "./uploadRates";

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
export const rebasePrices = (
  base: DrawerValues["prices"],
  mine: DrawerValues["prices"],
  theirs: DrawerValues["prices"],
): DrawerValues["prices"] => {
  const prices: DrawerValues["prices"] = {};
  PRICE_FIELDS.forEach((field) => {
    const edited = isPriceEdited(base[field], mine[field]);
    const value = edited ? mine[field] : theirs[field];
    if (value !== undefined) {
      prices[field] = value;
    }
  });
  return prices;
};

export const rebaseValues = (
  base: DrawerValues,
  mine: DrawerValues,
  theirs: DrawerValues,
): DrawerValues => {
  const prices = rebasePrices(base.prices, mine.prices, theirs.prices);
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
  changedPositions: number[];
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
  const unchanged = new Set<string>();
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
    const merged = saved ? { ...saved, ...row } : row;
    if (saved && isSameRow(saved, merged)) unchanged.add(key);
    byKey.set(key, merged);
    uploaded.set(key, row);
  });
  const keys = Array.from(byKey.keys());
  const positionsWhere = (isWanted: (key: string) => boolean) =>
    keys
      .map((key, position) => (isWanted(key) ? position : -1))
      .filter((position) => position >= 0);
  return {
    request: {
      rows: Array.from(byKey.values()).map(toEditableRow),
      expected_version: list.version,
    },
    positions: positionsWhere((key) => uploaded.has(key)),
    changedPositions: positionsWhere(
      (key) => uploaded.has(key) && !unchanged.has(key),
    ),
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

export const isOnRowOutside = (
  problem: ModelPriceProblem,
  positions: number[],
) =>
  problem.row !== null &&
  problem.row !== undefined &&
  !positions.includes(problem.row);

// A re-uploaded export would repeat the warnings of every row it leaves as it is, so those are left out. Yet a
// changed row can raise a warning on one it leaves as it is, such as an alias whose target the upload now prices
// under a second provider, so a warning there stays when the saved list didn't have it. An upload keeps the saved
// rows at their positions, so a row's warnings before and after share its position.
export const warningsOfUpload = (
  warnings: ModelPriceProblem[],
  savedWarnings: ModelPriceProblem[],
  changedPositions: number[],
): ModelPriceProblem[] =>
  warnings.filter(
    (warning) =>
      !isOnRowOutside(warning, changedPositions) ||
      !savedWarnings.some(
        (saved) => saved.row === warning.row && saved.code === warning.code,
      ),
  );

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

const describeOtherRowError = (
  error: ModelPriceProblem,
  row: ModelPriceRow,
): string => {
  const target = row.alias_of?.model?.trim();
  return error.code === "alias_target_unpriced" && target
    ? `${rowLabel(row)} is priced like ${target}. Delete or change that alias first.`
    : `${rowLabel(row)}: ${error.message}`;
};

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
      message: row ? describeOtherRowError(error, row) : error.message,
    };
  });

// A model or provider with no built-in price is what a custom model or a
// custom provider is, so asking to confirm it would come on every save of one,
// own price or alias alike.
const NOT_BLOCKING = new Set(["provider_unpriced", "no_base"]);

// Says which spans a row prices ("saved as X" on older backends). It comes on
// every save of a name with a "/", so asking to confirm it would never stop.
const INFORMATIONAL = new Set(["name_normalized"]);

export const isInformational = (warning: ModelPriceProblem) =>
  INFORMATIONAL.has(warning.code);

export const blockingWarnings = (
  warnings: ModelPriceProblem[],
): ModelPriceProblem[] =>
  warnings.filter(
    (warning) => !isInformational(warning) && !NOT_BLOCKING.has(warning.code),
  );

const OUT_OF_RANGE = /^(\S+) per 1M tokens is far from the built-in ([^:\s]+)/;
const PER_TOKEN_HINT = "Prices in the file are per token.";
const FAR_FROM_SAVED_RATE =
  /^The (\S+) rate changed from (\S+) to (\S+), (over 3 times|under a third of) the saved rate\.?$/;

// The backend names a rate by its usage key and gives bare numbers; the page names fields by label and unit.
export const describeFarFromSavedRate = (
  problem: ModelPriceProblem,
  fields: ModelPriceFieldDef[],
): string => {
  const match =
    problem.code === "far_from_saved"
      ? FAR_FROM_SAVED_RATE.exec(problem.message)
      : null;
  const field = match ? findField(fields, match[1]) : undefined;
  if (!match || !field) return problem.message;
  const [, , from, to, distance] = match;
  return `${field.label} changed from ${describeQuotedRate(
    from,
  )} to ${describeQuotedRate(to)} per ${describeRatePer(
    field.rate_per,
    field.unit,
  )}, ${distance} the saved rate.`;
};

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
  if (problem.code === "far_from_saved") return problem.message;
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
  fields: ModelPriceFieldDef[] = [],
): string => {
  const row = typeof problem.row === "number" ? rows[problem.row] : undefined;
  const field = priceFieldOf(problem.field);
  const message = field
    ? describeFieldProblem(problem, field)
    : describeFarFromSavedRate(problem, fields);
  return row ? `${rowLabel(row)}: ${message}` : message;
};
