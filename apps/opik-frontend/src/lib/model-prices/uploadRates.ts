import type { ModelPriceFieldDef, ModelPriceRow } from "./types";
import { canonicalPrice, multipliedBy } from "./rows";
import {
  MAX_RATE_DECIMALS,
  MAX_RATE_PER,
  MAX_RATES_PER_ROW,
  canonicalFieldKey,
  findField,
  newFieldOf,
  validateNewFieldKey,
  validateRate,
} from "./fields";
import { describeRatePer } from "./units";

export const CUSTOM_RATES_KEY = "custom_rates";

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

export interface RatedUpload {
  row: ModelPriceRow;
  where: string;
  rates: UploadedRate[];
}

type ReadRates = { rates: UploadedRate[]; errors: string[] };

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

// As Export writes them: "web_search_requests=10/1000; image_count=0.04" in a CSV cell, a list of
// { field_key, rate } in JSON rows, or an object of rates keyed by usage key. isPerUnit reads a rate that doesn't say
// what it's quoted per as per one unit, as a LiteLLM file prices everything.
export const readUploadedRates = (
  value: unknown,
  isPerUnit = false,
): ReadRates => {
  const errors: string[] = [];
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
      return read(item.field_key, item.rate, item.rate_per ?? undefined);
    });
  } else if (isRecord(value)) {
    rates = Object.entries(value).flatMap(([key, rate]) => read(key, rate));
  } else {
    errors.push(
      'custom_rates must be an object of rates, like { "web_search_requests": 0.01 }',
    );
  }
  return { rates, errors };
};

const describePer = (per: number, field: ModelPriceFieldDef) =>
  describeRatePer(per, field.unit);

const describeQuotedRate = (rate: string) => {
  const [integer, fraction] = rate.split(".");
  return `$${integer.replace(/\B(?=(\d{3})+$)/g, ",")}${
    fraction ? `.${fraction}` : ""
  }`;
};

// Keys are matched to the organization's fields as the backend matches them; a key with no field becomes a new one,
// read from its name and quoted per what the file says, saved with the prices.
export const resolveUploadedRates = (
  rated: RatedUpload[],
  fields: ModelPriceFieldDef[],
): { errors: string[]; newFields: ModelPriceFieldDef[] } => {
  const errors: string[] = [];
  const ownFieldCount = fields.filter((field) => !field.built_in).length;
  const added = new Map<string, ModelPriceFieldDef>();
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
        const problem = validateNewFieldKey(key, ownFieldCount + added.size);
        if (problem) {
          errors.push(`${where}: ${key}: ${problem.message}`);
        } else {
          const named = newFieldOf(key);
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
  return { errors, newFields: Array.from(added.values()) };
};
