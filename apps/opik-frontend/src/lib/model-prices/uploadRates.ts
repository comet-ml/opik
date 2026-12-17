import type {
  ModelPriceFieldDef,
  ModelPriceRow,
  PricedFieldUnit,
} from "./types";
import { canonicalPrice, multipliedBy } from "./rows";
import {
  MAX_FIELDS,
  MAX_RATE_DECIMALS,
  MAX_RATE_PER,
  MAX_RATES_PER_ROW,
  canonicalFieldKey,
  findField,
  findKnownUsageKey,
  knownFieldOf,
  newFieldOf,
  validateFieldKey,
  validateRate,
} from "./fields";
import { PRICED_FIELD_UNITS, describeRatePer, unitName } from "./units";

export const CUSTOM_RATES_KEY = "custom_rates";
export const CUSTOM_RATE_UNITS_KEY = "custom_rate_units";

export const SKIPPED_RATES_NOTE =
  "Custom rates in the file aren't imported. Models keep the rates they have; change them in each model's drawer.";

const EXPONENT = /^(-?)(\d+)(?:\.(\d*))?[eE]([+-]?\d+)$/;
const MAX_EXPONENT = 30;

// Excel saves a small number like 0.0000001 as 1E-07, and JSON.parse reads 1e-7 back as a number that prints the
// same way. The digits are moved as text, so none are lost to floats.
export const withoutExponent = (text: string) => {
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

export interface UploadedRate {
  field_key: string;
  rate: string;
  per?: number;
  isPerUnit?: boolean;
}

export interface UploadedUnit {
  field_key: string;
  unit: PricedFieldUnit;
}

export interface RatedUpload {
  row: ModelPriceRow;
  where: string;
  rates: UploadedRate[];
  units?: UploadedUnit[];
}

type ReadRates = {
  rates: UploadedRate[];
  units: UploadedUnit[];
  errors: string[];
};

type ReadUnits = { units: UploadedUnit[]; errors: string[] };

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const textOf = (value: unknown) =>
  typeof value === "number"
    ? withoutExponent(String(value))
    : typeof value === "string"
      ? withoutExponent(value.trim())
      : undefined;

// A tiny rate per one token can have more decimals than a rate may, and fit once quoted per 1M tokens. Quoting takes off
// at most as many decimals as MAX_RATE_PER has zeros, so a rate with more than that can never fit.
const MAX_PER_UNIT_DECIMALS =
  MAX_RATE_DECIMALS + String(MAX_RATE_PER).length - 1;

const decimalsOf = (rate: string) =>
  (canonicalPrice(rate).split(".")[1] ?? "").length;

const checkRate = (
  key: string,
  rate: unknown,
  per: unknown,
  errors: string[],
  isPerUnit: boolean,
): UploadedRate | undefined => {
  if (!key) {
    errors.push("a custom rate has no usage key");
    return undefined;
  }
  const text = textOf(rate);
  const isQuotedLater = isPerUnit && per === undefined;
  const problem = validateRate(text);
  const mayFitOnceQuoted =
    isQuotedLater &&
    problem?.code === "too_many_decimals" &&
    decimalsOf(text ?? "") <= MAX_PER_UNIT_DECIMALS;
  if ((problem && !mayFitOnceQuoted) || text === undefined) {
    errors.push(
      `${key}: ${problem?.message ?? "Type a plain number, like 0.01"}`,
    );
    return undefined;
  }
  if (Number(canonicalPrice(text)) === 0) {
    errors.push(
      `${key} must be above 0. Leave it out if this model doesn't charge for it`,
    );
    return undefined;
  }
  if (isQuotedLater) {
    return { field_key: key, rate: canonicalPrice(text), isPerUnit: true };
  }
  if (per === undefined) return { field_key: key, rate: canonicalPrice(text) };
  const quotedPer = Number(textOf(per));
  if (
    !Number.isInteger(quotedPer) ||
    quotedPer < 1 ||
    quotedPer > MAX_RATE_PER
  ) {
    errors.push(
      `${key}: the number after the slash is what the rate is quoted per, a whole number from 1 to ${MAX_RATE_PER.toLocaleString(
        "en-US",
      )}`,
    );
    return undefined;
  }
  return { field_key: key, rate: canonicalPrice(text), per: quotedPer };
};

const unitOfText = (text: string): PricedFieldUnit | undefined => {
  const lower = text.trim().toLowerCase();
  return PRICED_FIELD_UNITS.find(
    (unit) => lower === unit || lower === unitName(unit, 2),
  );
};

const UNIT_CHOICES = `${PRICED_FIELD_UNITS.slice(0, -1).join(", ")} or ${
  PRICED_FIELD_UNITS[PRICED_FIELD_UNITS.length - 1]
}`;

const checkUnit = (
  key: string,
  unit: unknown,
  errors: string[],
): UploadedUnit | undefined => {
  if (!key) {
    errors.push("a unit has no usage key");
    return undefined;
  }
  const found = typeof unit === "string" ? unitOfText(unit) : undefined;
  if (!found) {
    errors.push(
      `${key}: '${String(unit ?? "").trim()}' isn't a unit Opik knows. Use ${UNIT_CHOICES}`,
    );
    return undefined;
  }
  return { field_key: key, unit: found };
};

// "clip_seconds=second; tts_chars=character" in a CSV cell, like custom_rates, or an object of units keyed by usage key.
export const readUploadedUnits = (value: unknown): ReadUnits => {
  const errors: string[] = [];
  const read = (key: string, unit: unknown): UploadedUnit[] => {
    const checked = checkUnit(key.trim(), unit, errors);
    return checked ? [checked] : [];
  };
  let units: UploadedUnit[] = [];
  if (value === null || value === undefined) {
    units = [];
  } else if (typeof value === "string") {
    units = value
      .split(";")
      .map((part) => part.trim())
      .filter(Boolean)
      .flatMap((part) => {
        const at = part.indexOf("=");
        if (at < 0) {
          errors.push(`"${part}" isn't a unit, like clip_seconds=second`);
          return [];
        }
        return read(part.slice(0, at), part.slice(at + 1));
      });
  } else if (isRecord(value)) {
    units = Object.entries(value).flatMap(([key, unit]) => read(key, unit));
  } else {
    errors.push(
      `${CUSTOM_RATE_UNITS_KEY} must be an object of units, like { "clip_seconds": "second" }`,
    );
  }
  const seen = new Set<string>();
  units.forEach((unit) => {
    const key = canonicalFieldKey(unit.field_key);
    if (seen.has(key.toLowerCase())) {
      errors.push(`"${key}" has more than one unit`);
    }
    seen.add(key.toLowerCase());
  });
  return { units, errors };
};

export const describeUnitWithoutRate = (where: string, key: string) =>
  `${where}: ${canonicalFieldKey(key)} has a unit but no rate.`;

// As Export writes them: "web_search_requests=10/1000; image_count=0.04" in a CSV cell, a list of
// { field_key, rate, rate_per, unit } in JSON rows, or an object of rates keyed by usage key. isPerUnit reads a rate
// that doesn't say what it's quoted per as per one unit, as a LiteLLM file prices everything.
export const readUploadedRates = (
  value: unknown,
  isPerUnit = false,
): ReadRates => {
  const errors: string[] = [];
  const units: UploadedUnit[] = [];
  const read = (key: string, rate: unknown, per?: unknown): UploadedRate[] => {
    const checked = checkRate(key.trim(), rate, per, errors, isPerUnit);
    return checked ? [checked] : [];
  };
  let rates: UploadedRate[] = [];
  if (value === null || value === undefined) {
    rates = [];
  } else if (typeof value === "string") {
    rates = value
      .split(";")
      .map((part) => part.trim())
      .filter(Boolean)
      .flatMap((part) => {
        const at = part.indexOf("=");
        if (at < 0) {
          errors.push(
            `"${part}" isn't a custom rate, like web_search_requests=10/1000`,
          );
          return [];
        }
        const [rate, per] = part.slice(at + 1).split("/");
        return read(part.slice(0, at), rate, per);
      });
  } else if (Array.isArray(value)) {
    rates = value.flatMap((item) => {
      if (!isRecord(item) || typeof item.field_key !== "string") {
        errors.push("each custom rate needs a field_key and a rate");
        return [];
      }
      if (item.unit !== undefined && item.unit !== null && item.unit !== "") {
        const unit = checkUnit(item.field_key.trim(), item.unit, errors);
        if (unit) units.push(unit);
      }
      return read(item.field_key, item.rate, item.rate_per ?? undefined);
    });
  } else if (isRecord(value)) {
    rates = Object.entries(value).flatMap(([key, rate]) => read(key, rate));
  } else {
    errors.push(
      'custom_rates must be an object of rates, like { "web_search_requests": 0.01 }',
    );
  }
  return { rates, units, errors };
};

const describePer = (per: number, field: ModelPriceFieldDef) =>
  describeRatePer(per, field.unit);

export const describeQuotedRate = (rate: string) => {
  const [integer, fraction] = rate.split(".");
  return `$${integer.replace(/\B(?=(\d{3})+$)/g, ",")}${
    fraction ? `.${fraction}` : ""
  }`;
};

const describeUploadFieldLimit = (added: number, own: number) =>
  `This file adds ${added} new custom ${
    added === 1 ? "field" : "fields"
  }, but your organization has ${own} and the most is ${MAX_FIELDS}.`;

// A unit can only name what a new field counts: a saved field's rates, and the rows that bill them, are in its unit.
const unitsOfNewKeys = (
  rated: RatedUpload[],
  fields: ModelPriceFieldDef[],
  errors: string[],
) => {
  const given = new Map<string, { unit: PricedFieldUnit; where: string }>();
  const keyOf = (fieldKey: string) =>
    (
      findField(fields, fieldKey)?.field_key ?? canonicalFieldKey(fieldKey)
    ).toLowerCase();
  rated.forEach(({ where, rates, units = [] }) => {
    const ratedKeys = new Set(rates.map((rate) => keyOf(rate.field_key)));
    units.forEach(({ field_key: fieldKey, unit }) => {
      const known = findField(fields, fieldKey);
      const key = known?.field_key ?? canonicalFieldKey(fieldKey);
      if (!ratedKeys.has(key.toLowerCase())) {
        errors.push(describeUnitWithoutRate(where, key));
      } else if (known) {
        if (known.unit !== unit) {
          errors.push(
            `${where}: ${key} is quoted per ${unitName(
              known.unit,
              1,
            )}, so a file can't change its unit.`,
          );
        }
      } else {
        const first = given.get(key.toLowerCase());
        if (!first) {
          given.set(key.toLowerCase(), { unit, where });
        } else if (first.unit !== unit) {
          errors.push(
            `${where}: ${key} has the unit ${unit}, but ${first.where} gives it ${first.unit}. Use one unit for a new field.`,
          );
        }
      }
    });
  });
  return given;
};

// Keys are matched to the organization's fields as the backend matches them; a key with no field becomes a new one,
// counted in the unit the file gives it or else one read from its name, quoted per what the file says, and saved with
// the prices.
export const resolveUploadedRates = (
  rated: RatedUpload[],
  fields: ModelPriceFieldDef[],
): { errors: string[]; newFields: ModelPriceFieldDef[] } => {
  const errors: string[] = [];
  const ownFieldCount = fields.filter((field) => !field.built_in).length;
  const added = new Map<string, ModelPriceFieldDef>();
  const givenUnits = unitsOfNewKeys(rated, fields, errors);
  rated.forEach(({ row, where, rates }) => {
    if (rates.length > MAX_RATES_PER_ROW) {
      errors.push(`${where}: at most ${MAX_RATES_PER_ROW} custom rates.`);
    }
    const seen = new Set<string>();
    row.custom_rates = rates.map((rate) => {
      const known = findField([...fields, ...added.values()], rate.field_key);
      const key = known?.field_key ?? canonicalFieldKey(rate.field_key);
      if (seen.has(key.toLowerCase())) {
        errors.push(`${where}: "${key}" is listed twice.`);
      }
      seen.add(key.toLowerCase());
      let field = known;
      if (known) {
        if (rate.per !== undefined && rate.per !== known.rate_per) {
          errors.push(
            `${where}: ${key} is quoted per ${describePer(
              rate.per,
              known,
            )} in the file, but its field is quoted per ${describePer(
              known.rate_per,
              known,
            )}. Change the rate to match.`,
          );
        }
      } else {
        const problem = validateFieldKey(key, { forField: true });
        if (problem) {
          errors.push(`${where}: ${key}: ${problem.message}`);
        } else {
          const givenUnit = givenUnits.get(key.toLowerCase())?.unit;
          const knownKey = findKnownUsageKey(key);
          const isKnown =
            knownKey !== undefined &&
            (givenUnit === undefined || givenUnit === knownKey.unit);
          const named = isKnown
            ? { ...knownFieldOf(knownKey), field_key: key }
            : newFieldOf(key, givenUnit);
          // A provider's usage key is quoted per 1K, as the field picker adds it, so a bare rate meant per search would
          // bill per 1K searches: the file has to say which it is.
          if (
            isKnown &&
            named.rate_per !== 1 &&
            rate.per === undefined &&
            !rate.isPerUnit
          ) {
            errors.push(
              `${where}: ${key} would be a new field, quoted per ${describePer(
                named.rate_per,
                named,
              )}. Add what the rate is per after a slash (rate_per in JSON), like ${
                rate.rate
              }/${named.rate_per} or ${rate.rate}/1.`,
            );
          }
          field = { ...named, rate_per: rate.per ?? named.rate_per };
          added.set(key.toLowerCase(), field);
        }
      }
      if (!rate.isPerUnit || !field) return { field_key: key, rate: rate.rate };
      const quoted = multipliedBy(rate.rate, field.rate_per);
      const outOfRange = validateRate(quoted);
      if (outOfRange) {
        errors.push(
          `${where}: ${key} is ${describeQuotedRate(quoted)} per ${describePer(
            field.rate_per,
            field,
          )}, as a LiteLLM file's rates are per one unit. ${outOfRange.message}.`,
        );
      }
      return { field_key: key, rate: quoted };
    });
  });
  if (ownFieldCount + added.size > MAX_FIELDS) {
    errors.push(describeUploadFieldLimit(added.size, ownFieldCount));
  }
  return { errors, newFields: Array.from(added.values()) };
};
