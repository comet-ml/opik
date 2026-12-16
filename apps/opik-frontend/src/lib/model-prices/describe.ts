import type {
  BuiltInPrice,
  ModelPriceFieldDef,
  ModelPriceHistoryEntry,
  ModelPriceRate,
  ModelPriceReplaceResult,
  ModelPriceRow,
  PriceField,
} from "./types";
import { PRICE_FIELDS } from "./types";
import { inheritedPrice, isSameRow, toEditableRow } from "./rows";
import {
  describeFieldChanges,
  describeRawRate,
  fieldLabel,
  findField,
} from "./fields";
import { describeRatePer } from "./units";

export const PRICE_LABELS: Record<PriceField, string> = {
  input_price: "Input",
  output_price: "Output",
  cache_read_price: "Cache read",
  cache_write_price: "Cache write",
};

export type BuiltInOf = (row: ModelPriceRow) => BuiltInPrice | undefined;

export const describeProvider = (provider?: string | null) =>
  provider?.trim() ? provider.trim() : "any provider";

export const rowLabel = (row: ModelPriceRow) =>
  `${row.model} on ${describeProvider(row.provider)}`;

export const describeRemoval = (
  fallsBackToBuiltIn: boolean,
  hasCustomRates = false,
) =>
  [
    fallsBackToBuiltIn
      ? "Spans saved after this use Opik's built-in price for this model."
      : "Spans saved after this won't have a price for this model.",
    hasCustomRates ? "Its custom rates are removed too." : "",
    "Spans already saved keep their cost.",
  ]
    .filter(Boolean)
    .join(" ");

export const SPANS_OWN_PROVIDER_SUFFIX = " on the span's own provider";

export const describeAliasTarget = (row: ModelPriceRow) => {
  const model = row.alias_of?.model?.trim() ?? "";
  const provider = row.alias_of?.provider?.trim();
  return provider
    ? `${model} on ${provider}`
    : `${model}${SPANS_OWN_PROVIDER_SUFFIX}`;
};

const perOf = (key: string, fields: ModelPriceFieldDef[]) => {
  const field = findField(fields, key);
  return field
    ? ` per ${describeRatePer(field.rate_per, field.unit)}`
    : undefined;
};

const describeRate = (rate: ModelPriceRate, fields: ModelPriceFieldDef[]) => {
  const per = perOf(rate.field_key, fields);
  return per ? `${rate.field_key} $${rate.rate}${per}` : describeRawRate(rate);
};

export const describePrices = (
  row: ModelPriceRow,
  fields: ModelPriceFieldDef[] = [],
) => {
  const editable = toEditableRow(row);
  const parts = PRICE_FIELDS.filter((field) => editable[field]).map(
    (field) => `${PRICE_LABELS[field].toLowerCase()} ${editable[field]}`,
  );
  const rates = (editable.custom_rates ?? []).map((rate) =>
    describeRate(rate, fields),
  );
  // Tokens then bill at Opik's built-in price, or nothing for a model it has no price for.
  if (!parts.length && rates.length)
    parts.push("built-in token prices, if any");
  parts.push(...rates);
  return parts.length ? parts.join(" · ") : "built-in prices";
};

const describeRateChanges = (
  from: ModelPriceRow,
  to: ModelPriceRow,
  fields: ModelPriceFieldDef[],
) => {
  const before = new Map(
    (from.custom_rates ?? []).map((rate) => [rate.field_key, rate.rate]),
  );
  const after = new Map(
    (to.custom_rates ?? []).map((rate) => [rate.field_key, rate.rate]),
  );
  const keys = [...new Set([...before.keys(), ...after.keys()])].sort();
  return keys
    .filter((key) => before.get(key) !== after.get(key))
    .map((key) => {
      const was = before.get(key);
      const now = after.get(key);
      const per = perOf(key, fields);
      if (!per) return `rate ${key} ${was ?? "not set"} → ${now ?? "removed"}`;
      return now === undefined
        ? `rate ${key} $${was}${per} → removed`
        : `rate ${key} ${was === undefined ? "not set" : `$${was}`} → $${now}${per}`;
    });
};

export const describeRowPrice = (
  row: ModelPriceRow,
  fields: ModelPriceFieldDef[] = [],
) =>
  row.kind === "alias"
    ? `priced like ${describeAliasTarget(row)}`
    : describePrices(row, fields);

export const describeChanges = (
  before: ModelPriceRow,
  after: ModelPriceRow,
  builtInOf: BuiltInOf,
  fields: ModelPriceFieldDef[] = [],
): string[] => {
  const from = toEditableRow(before);
  const to = toEditableRow(after);
  const unset = (row: ModelPriceRow, field: PriceField) => {
    const builtIn = builtInOf(row);
    const inherited = inheritedPrice(builtIn, row, field);
    if (!inherited) return "not set";
    return inherited === builtIn?.[field] ? "built-in" : "0 (input is free)";
  };
  const lines: string[] = [];
  if (from.model !== to.model) {
    lines.push(`model ${from.model} → ${to.model}`);
  }
  if (from.provider !== to.provider) {
    lines.push(
      `provider ${describeProvider(from.provider)} → ${describeProvider(
        to.provider,
      )}`,
    );
  }
  if (from.kind !== to.kind) {
    lines.push(
      to.kind === "alias"
        ? `now priced like ${describeAliasTarget(to)}`
        : `now has its own prices: ${describePrices(to, fields)}`,
    );
  } else if (to.kind === "alias") {
    if (describeAliasTarget(from) !== describeAliasTarget(to)) {
      lines.push(
        `priced like ${describeAliasTarget(from)} → ${describeAliasTarget(to)}`,
      );
    }
  } else {
    PRICE_FIELDS.forEach((field) => {
      if (from[field] !== to[field]) {
        lines.push(
          `${PRICE_LABELS[field].toLowerCase()} ${
            from[field] ?? unset(from, field)
          } → ${to[field] ?? unset(to, field)}`,
        );
      }
    });
    lines.push(...describeRateChanges(from, to, fields));
  }
  if (from.note !== to.note) {
    lines.push("note changed");
  }
  return lines;
};

const describeFieldEntry = (entry: ModelPriceHistoryEntry) => {
  const { before_field: before, after_field: after } = entry;
  if (entry.action === "created" && after) return `added ${fieldLabel(after)}`;
  if (entry.action === "deleted" && before) {
    return `removed ${fieldLabel(before)}`;
  }
  if (before && after) {
    const changes = describeFieldChanges(before, after);
    return `${fieldLabel(after)}: ${
      changes.length ? changes.join(", ") : "no visible change"
    }`;
  }
  return `${entry.action} a field`;
};

export const describeHistoryEntry = (
  entry: ModelPriceHistoryEntry,
  builtInOf: BuiltInOf,
) => {
  if (entry.entity === "field") return describeFieldEntry(entry);
  if (entry.action === "created" && entry.after) {
    return `added ${rowLabel(entry.after)}: ${describeRowPrice(entry.after)}`;
  }
  if (entry.action === "deleted" && entry.before) {
    return entry.before.kind !== "alias" && builtInOf(entry.before)
      ? `restored the defaults of ${rowLabel(entry.before)}`
      : `removed ${rowLabel(entry.before)}`;
  }
  if (entry.before && entry.after) {
    const changes = describeChanges(entry.before, entry.after, builtInOf);
    return `${rowLabel(entry.after)}: ${
      changes.length ? changes.join(", ") : "no visible change"
    }`;
  }
  return `${entry.action} a row`;
};

const withoutRates = (row?: ModelPriceRow | null) =>
  row ? { ...row, custom_rates: undefined } : row;

// With custom rates off, the backend still lists field changes and rate-only updates, only without their rates, and
// the screen shows neither.
export const withoutCustomRates = (
  entries: ModelPriceHistoryEntry[],
): ModelPriceHistoryEntry[] =>
  entries.flatMap((entry) => {
    if (entry.entity === "field") return [];
    const stripped = {
      ...entry,
      before: withoutRates(entry.before),
      after: withoutRates(entry.after),
    };
    const ratesOnly =
      entry.action === "updated" &&
      stripped.before &&
      stripped.after &&
      isSameRow(stripped.before, stripped.after);
    return ratesOnly ? [] : [stripped];
  });

export interface HistoryVersion {
  version: number;
  createdAt: string;
  createdBy: string;
  added: number;
  changed: number;
  removed: number;
  lines: string[];
}

export const groupHistory = (
  entries: ModelPriceHistoryEntry[],
  builtInOf: BuiltInOf,
): HistoryVersion[] => {
  const versions: HistoryVersion[] = [];
  entries.forEach((entry) => {
    let current = versions[versions.length - 1];
    if (!current || current.version !== entry.list_version) {
      current = {
        version: entry.list_version,
        createdAt: entry.created_at,
        createdBy: entry.created_by,
        added: 0,
        changed: 0,
        removed: 0,
        lines: [],
      };
      versions.push(current);
    }
    if (entry.action === "created") current.added += 1;
    if (entry.action === "updated") current.changed += 1;
    if (entry.action === "deleted") current.removed += 1;
    current.lines.push(describeHistoryEntry(entry, builtInOf));
  });
  return versions;
};

// One version's changes can run onto the next page, so while older pages are
// not loaded, the oldest version so far may be missing some and is held back.
// Pages are read by offset: a save between two page loads pushes the end of
// one page onto the next, so an entry can arrive twice.
export const groupLoadedHistory = (
  entries: ModelPriceHistoryEntry[],
  hasOlder: boolean,
  builtInOf: BuiltInOf,
): HistoryVersion[] => {
  const seen = new Set<string>();
  const unique = entries.filter((entry) => {
    const key = `${entry.list_version}|${entry.entity ?? "price"}|${entry.row_id}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
  const versions = groupHistory(unique, builtInOf);
  return hasOlder ? versions.slice(0, -1) : versions;
};

export const describeReplaceResult = (
  result: ModelPriceReplaceResult,
  builtInOf: BuiltInOf,
  savedFields: ModelPriceFieldDef[] = [],
) => {
  const fields = [...(result.fields_created ?? []), ...savedFields];
  return {
    created: result.created.map(
      (row) => `${rowLabel(row)}: ${describeRowPrice(row, fields)}`,
    ),
    updated: result.updated.map((change) => {
      const changes = describeChanges(
        change.before,
        change.after,
        builtInOf,
        fields,
      );
      return `${rowLabel(change.after)}: ${
        changes.length ? changes.join(", ") : "no visible change"
      }`;
    }),
    deleted: result.deleted.map((row) => rowLabel(row)),
    fieldsCreated: (result.fields_created ?? []).map(
      (field) =>
        `${fieldLabel(field)}, quoted per ${describeRatePer(
          field.rate_per,
          field.unit,
        )}`,
    ),
    fieldsUpdated: (result.fields_updated ?? []).map((change) => {
      const changes = describeFieldChanges(change.before, change.after);
      return `${fieldLabel(change.after)}: ${
        changes.length ? changes.join(", ") : "no visible change"
      }`;
    }),
    fieldsDeleted: (result.fields_deleted ?? []).map(fieldLabel),
  };
};

export const summarizeBatch = (counts: {
  added: number;
  changed: number;
  unchanged: number;
}) => {
  const parts = [
    counts.added ? `${counts.added} added` : "",
    counts.changed ? `${counts.changed} changed` : "",
    counts.unchanged ? `${counts.unchanged} unchanged` : "",
  ].filter(Boolean);
  return parts.length ? parts.join(", ") : "Nothing changes";
};
