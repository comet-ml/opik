import type { ModelPriceAliasOf, ModelPriceRow, PriceField } from "./types";
import { PRICE_FIELDS } from "./types";
import { canonicalPrice, isDecimal } from "./rows";
import {
  ANY_PROVIDER_LABEL,
  CATALOG_TYPE_LABELS,
  emptyIfLabel,
} from "./catalog";
import { SPANS_OWN_PROVIDER_SUFFIX } from "./describe";
import { LiteLlmUpload, parseLiteLlmUpload } from "./litellm";

// Reads back what describeAliasTarget writes into an export's priced_like column.
const aliasTargetOf = (text: string): ModelPriceAliasOf => {
  if (text.endsWith(SPANS_OWN_PROVIDER_SUFFIX)) {
    return { model: text.slice(0, -SPANS_OWN_PROVIDER_SUFFIX.length).trim() };
  }
  const at = text.lastIndexOf(" on ");
  return at > 0
    ? { model: text.slice(0, at).trim(), provider: text.slice(at + 4).trim() }
    : { model: text.trim() };
};

// Excel and Google Sheets run a cell that starts with one of these as a formula, so a note like
// =HYPERLINK(...) would run when an exported file is opened. A leading quote keeps it text there. The quotes
// before the character are counted too, so taking one quote off on upload gives back the exact value.
const FORMULA_START = /^'*[=+\-@\t\r]/;

export const escapeCsvFormula = (value: string) =>
  FORMULA_START.test(value) ? `'${value}` : value;

const unescapeCsvFormula = (value: string) =>
  value.startsWith("'") && FORMULA_START.test(value.slice(1))
    ? value.slice(1)
    : value;

const cell = (record: Record<string, string>, key: string) =>
  (record[key] ?? "").trim();

const EXPONENT = /^(-?)(\d+)(?:\.(\d*))?[eE]([+-]?\d+)$/;
const MAX_EXPONENT = 30;

// Excel saves a small number like 0.0000001 as 1E-07. The digits are moved as text, so none are lost to floats.
const withoutExponent = (text: string) => {
  const match = EXPONENT.exec(text);
  if (!match || Math.abs(Number(match[4])) > MAX_EXPONENT) return text;
  const [, sign, integer, fraction = "", exponent] = match;
  const digits = integer + fraction;
  const point = integer.length + Number(exponent);
  if (point <= 0) return `${sign}0.${"0".repeat(-point)}${digits}`;
  if (point >= digits.length) {
    return `${sign}${digits}${"0".repeat(point - digits.length)}`;
  }
  return `${sign}${digits.slice(0, point)}.${digits.slice(point)}`;
};

// An upload is merged into the saved row, so an empty cell has to clear the saved value: otherwise exporting,
// emptying a price or note and uploading again changes nothing. A column the file leaves out keeps it.
const cleared = (record: Record<string, string>, key: string) =>
  key in record ? null : undefined;

// Export as CSV also lists built-in prices. Importing those as rows would turn
// each one into an organization price that no longer follows built-in updates.
const isDefaultType = (type: string) =>
  type.toLowerCase() === CATALOG_TYPE_LABELS.default.toLowerCase();

const describeSkippedDefaults = (count: number) =>
  `Skipped ${count} ${count === 1 ? "row" : "rows"} of type ${
    CATALOG_TYPE_LABELS.default
  }: ${
    count === 1 ? "it uses" : "they use"
  } the built-in price. To set your own price, change the type to ${
    CATALOG_TYPE_LABELS.override
  }.`;

export const priceColumnOf = (field: PriceField) => `${field}_per_1m`;

export const PRICE_FILE_COLUMNS = [
  "model",
  "provider",
  "type",
  "priced_like",
  ...PRICE_FIELDS.map(priceColumnOf),
  "note",
  "last_updated_at",
];

// Only an export with custom rates on writes it, and the upload reads it just to say the rates aren't imported.
const CUSTOM_RATES_COLUMN = "custom_rates";

const SKIPPED_RATES_NOTE =
  "Custom rates in the file aren't imported. Models keep the rates they have; change them in each model's drawer.";

const MAX_TYPO_DISTANCE = 2;

const uniq = (names: string[]) => Array.from(new Set(names));

const looseName = (name: string) =>
  name.toLowerCase().replace(/[^a-z0-9]/g, "");

const editDistance = (from: string, to: string) => {
  let previous = Array.from({ length: to.length + 1 }, (_, i) => i);
  for (let i = 1; i <= from.length; i += 1) {
    const current = [i];
    for (let j = 1; j <= to.length; j += 1) {
      current[j] = Math.min(
        previous[j] + 1,
        current[j - 1] + 1,
        previous[j - 1] + (from[i - 1] === to[j - 1] ? 0 : 1),
      );
    }
    previous = current;
  }
  return previous[to.length];
};

const closestColumn = (name: string) =>
  PRICE_FILE_COLUMNS.map((column) => ({
    column,
    distance:
      looseName(column) === looseName(name)
        ? 0
        : editDistance(column, name.toLowerCase()),
  }))
    .filter(({ distance }) => distance <= MAX_TYPO_DISTANCE)
    .sort((left, right) => left.distance - right.distance)[0]?.column;

// A column the upload doesn't know would otherwise be dropped like a column the file leaves out, so a typo
// such as "ouput_price_per_1m" kept the saved output price and the preview said nothing.
const describeUnknownColumns = (
  names: string[],
  noun: "column" | "field",
): string[] => {
  const guesses = uniq(
    names.filter(
      (name) =>
        name &&
        name !== CUSTOM_RATES_COLUMN &&
        !PRICE_FILE_COLUMNS.includes(name),
    ),
  ).map((name) => ({ name, column: closestColumn(name) }));
  const suggested = guesses.flatMap(({ name, column }) =>
    column ? [`Unknown ${noun} "${name}". Did you mean "${column}"?`] : [],
  );
  const rest = guesses.filter(({ column }) => !column).map(({ name }) => name);
  if (!rest.length) return suggested;
  const many = rest.length > 1;
  return [
    ...suggested,
    `Unknown ${noun}${many ? "s" : ""} ${rest
      .map((name) => `"${name}"`)
      .join(", ")}. Remove ${many ? "them" : "it"} or rename ${
      many ? "them" : "it"
    } to one of: ${PRICE_FILE_COLUMNS.join(", ")}.`,
  ];
};

const describeRepeatedColumns = (names: string[]): string[] =>
  uniq(names.filter((name, i) => name && names.indexOf(name) !== i)).map(
    (name) => `Column "${name}" appears more than once. Keep one.`,
  );

type CsvRecord = { values: string[]; line: number };

const isLineBreak = (input: string, i: number) =>
  input[i] === "\n" || (input[i] === "\r" && input[i + 1] !== "\n");

// RFC 4180: a quoted field may hold commas, line breaks and "" for a quote.
const readCsv = (text: string): { records: CsvRecord[]; isClosed: boolean } => {
  const input = text.replace(/^\uFEFF/, "");
  const records: CsvRecord[] = [];
  let values: string[] = [];
  let field = "";
  let inQuotes = false;
  let line = 1;
  let recordLine = 1;
  for (let i = 0; i < input.length; i += 1) {
    const char = input[i];
    if (inQuotes) {
      if (char !== '"') {
        field += char;
        if (isLineBreak(input, i)) line += 1;
      } else if (input[i + 1] === '"') {
        field += '"';
        i += 1;
      } else {
        inQuotes = false;
      }
    } else if (char === '"') {
      inQuotes = true;
    } else if (char === ",") {
      values.push(field);
      field = "";
    } else if (char === "\n" || char === "\r") {
      if (char === "\r" && input[i + 1] === "\n") i += 1;
      values.push(field);
      records.push({ values, line: recordLine });
      values = [];
      field = "";
      line += 1;
      recordLine = line;
    } else {
      field += char;
    }
  }
  if (field || values.length) {
    values.push(field);
    records.push({ values, line: recordLine });
  }
  return {
    records: records.filter((record) =>
      record.values.some((value) => value.trim()),
    ),
    isClosed: !inQuotes,
  };
};

export const parsePriceCsv = (text: string): LiteLlmUpload => {
  const { records: csv, isClosed } = readCsv(text);
  if (!isClosed) {
    return {
      rows: [],
      errors: ["This isn't valid CSV. A quote is opened but never closed."],
    };
  }
  const [header, ...lines] = csv;
  const columns = (header?.values ?? []).map((name) => name.trim());
  if (!columns.includes("model")) {
    return {
      rows: [],
      errors: [
        'Expected a header row with a "model" column, like the one Export as CSV writes.',
      ],
    };
  }
  const records = lines.map(({ values }) =>
    Object.fromEntries(
      columns.map((name, i) => [name, unescapeCsvFormula(values[i] ?? "")]),
    ),
  );
  const upload = parseRecords(records, (index) => `Line ${lines[index].line}`);
  return {
    ...upload,
    errors: [
      ...describeUnknownColumns(columns, "column"),
      ...describeRepeatedColumns(columns),
      ...upload.errors,
    ],
  };
};

const parseRecords = (
  records: Record<string, string>[],
  lineOf: (index: number) => string,
): LiteLlmUpload => {
  const rows: ModelPriceRow[] = [];
  const errors: string[] = [];
  let skippedDefaults = 0;
  let skippedRates = false;
  records.forEach((record, index) => {
    const model = cell(record, "model");
    if (!model) {
      errors.push(`${lineOf(index)}: model is empty.`);
      return;
    }
    if (isDefaultType(cell(record, "type"))) {
      skippedDefaults += 1;
      return;
    }
    const provider = emptyIfLabel(cell(record, "provider"), ANY_PROVIDER_LABEL);
    const note = cell(record, "note") || cleared(record, "note");
    const pricedLike = cell(record, "priced_like");
    if (pricedLike) {
      rows.push({
        model,
        provider,
        kind: "alias",
        alias_of: aliasTargetOf(pricedLike),
        ...(note !== undefined && { note }),
      });
      return;
    }

    const where = `${lineOf(index)} (${model})`;
    const hasRates = Boolean(cell(record, CUSTOM_RATES_COLUMN));
    if (hasRates) skippedRates = true;
    const row: ModelPriceRow = { model, provider, kind: "fixed" };
    let priced = false;
    let invalid = false;
    PRICE_FIELDS.forEach((field) => {
      const column = priceColumnOf(field);
      const raw = cell(record, column);
      if (!raw) {
        const value = cleared(record, column);
        if (value !== undefined) row[field] = value;
        return;
      }
      const value = canonicalPrice(withoutExponent(raw));
      if (!isDecimal(value) || value.startsWith("-")) {
        errors.push(
          `${where}: ${column} must be a number of dollars per 1M tokens, 0 or more.`,
        );
        invalid = true;
        return;
      }
      row[field] = value;
      priced = true;
    });
    if (note !== undefined) row.note = note;
    if (invalid) return;
    // A row with only custom rates still goes through, so a saved model keeps its rates when the file comes back.
    if (priced || hasRates) {
      rows.push(row);
    } else {
      errors.push(`${where}: no price columns found.`);
    }
  });
  return {
    rows,
    errors,
    notes: [
      ...(skippedDefaults ? [describeSkippedDefaults(skippedDefaults)] : []),
      ...(skippedRates ? [SKIPPED_RATES_NOTE] : []),
    ],
  };
};

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

// Export as JSON writes the same rows as Export as CSV, as an array of objects.
const parseExportedJson = (text: string): LiteLlmUpload => {
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch (error) {
    return {
      rows: [],
      errors: ["This isn't valid JSON. Check for a missing comma or quote."],
    };
  }
  if (!Array.isArray(parsed) || !parsed.every(isRecord)) {
    return {
      rows: [],
      errors: [
        'Expected the rows Export as JSON writes, like [{ "model": "gpt-5", "provider": "openai", "input_price_per_1m": "1.25" }].',
      ],
    };
  }
  const records = parsed.map((record) =>
    Object.fromEntries(
      Object.entries(record).map(([name, value]) => [
        name.trim(),
        value === null || value === undefined ? "" : String(value),
      ]),
    ),
  );
  const upload = parseRecords(records, (index) => `Row ${index + 1}`);
  return {
    ...upload,
    errors: [
      ...describeUnknownColumns(records.flatMap(Object.keys), "field"),
      ...upload.errors,
    ],
  };
};

export const parsePriceUpload = (text: string): LiteLlmUpload => {
  const start = text.trimStart();
  if (start.startsWith("{")) return parseLiteLlmUpload(text);
  if (start.startsWith("[")) return parseExportedJson(text);
  return parsePriceCsv(text);
};
