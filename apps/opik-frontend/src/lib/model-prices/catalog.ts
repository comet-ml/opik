import type {
  BuiltInPrice,
  CatalogType,
  ModelPriceCatalog,
  ModelPriceCatalogEntry,
  ModelPriceList,
  ModelPriceRate,
  ModelPriceRates,
  ModelPriceRow,
  ModelPriceRowRef,
  PriceField,
  PricedFieldUnit,
} from "./types";
import { CACHE_FIELDS, PRICE_FIELDS } from "./types";
import {
  canonicalPrice,
  canonicalProviderOf,
  identityOf,
  inheritedPrice,
  priceKeyOf,
  vendorPriceKeyOf,
} from "./rows";
import type { BuiltInOf } from "./describe";
import { OPENROUTER_PROVIDER } from "./spanUsage";

export const CATALOG_TYPES: CatalogType[] = [
  "default",
  "override",
  "custom",
  "alias",
];

// How a price file names each type. An upload reads these back, so they stay as files already have them; the page
// says it in plainer words.
export const CATALOG_TYPE_LABELS: Record<CatalogType, string> = {
  default: "Default",
  override: "Override",
  custom: "Custom",
  alias: "Alias",
};

export const isCatalogType = (type: string): type is CatalogType =>
  Object.prototype.hasOwnProperty.call(CATALOG_TYPE_LABELS, type);

export const CUSTOM_LABEL = "Custom";

export const PRICE_FROM_LABELS: Record<CatalogType, string> = {
  default: "Opik",
  override: CUSTOM_LABEL,
  custom: CUSTOM_LABEL,
  alias: CUSTOM_LABEL,
};

// The catalog comes from the backend, which can be newer than this page, so a
// type it adds later still gets a name.
export const catalogTypeLabel = (type: string): string =>
  isCatalogType(type)
    ? PRICE_FROM_LABELS[type]
    : type.charAt(0).toUpperCase() + type.slice(1);

export const NOT_DEFAULT_TYPE = "not_default";
export const NOT_DEFAULT_LABEL = CUSTOM_LABEL;

export interface CatalogEntry {
  key: string;
  model: string;
  provider: string;
  type: CatalogType;
  mode?: string;
  builtIn?: BuiltInPrice;
  row?: ModelPriceRow;
  prices: Partial<Record<PriceField, string>>;
  aliasPrices?: Partial<Record<PriceField, string>>;
  pricedBy?: ModelPriceRowRef;
  // The type of the row that prices this default, which the page shows it as.
  pricedByType?: CatalogType;
  // Set for a model Opik bills per second of video or per character, never by its tokens.
  billedPer?: PricedFieldUnit;
  shadowsBuiltIn?: boolean;
  lastUpdatedAt?: string;
}

export const effectivePrices = (
  builtIn: BuiltInPrice | undefined,
  row: ModelPriceRow | undefined,
): Partial<Record<PriceField, string>> => {
  const prices: Partial<Record<PriceField, string>> = {};
  if (row?.kind === "alias") {
    return prices;
  }
  PRICE_FIELDS.forEach((field) => {
    const value =
      canonicalPrice(row?.[field]) || inheritedPrice(builtIn, row ?? {}, field);
    if (value) {
      prices[field] = value;
    }
  });
  return prices;
};

export const findBuiltIn = (
  builtIns: BuiltInPrice[],
  model: string,
  provider: string,
): BuiltInPrice | undefined =>
  builtInLookup(builtIns)({ model, provider, kind: "fixed" });

export const soleProviderOf = (
  prices: { model: string; provider: string }[],
  model: string,
): string | undefined => {
  const name = model.trim().toLowerCase();
  const providers = new Set(
    prices
      .filter((price) => price.provider && price.model.toLowerCase() === name)
      .map((price) => price.provider),
  );
  return providers.size === 1 ? [...providers][0] : undefined;
};

// As the backend's replacesVendorPrice: OpenRouter lists the price of one of the
// many providers it sends calls to, a gateway's row with the vendor's input and
// output rates can lack its other rates, and token rates would bill nothing on a
// model billed per second or per character.
const replacesVendorPrice = (gateway: BuiltInPrice, vendor: BuiltInPrice) => {
  const textFields: PriceField[] = ["input_price", "output_price"];
  const sameTextRates = textFields.every(
    (field) => canonicalPrice(gateway[field]) === canonicalPrice(vendor[field]),
  );
  const lacksARate = PRICE_FIELDS.some(
    (field) => Number(vendor[field]) > 0 && !(Number(gateway[field]) > 0),
  );
  return (
    gateway.provider !== OPENROUTER_PROVIDER &&
    textFields.some((field) => Number(gateway[field]) > 0) &&
    !(sameTextRates && lacksARate) &&
    !unitBilledPer(vendor.mode, vendor)
  );
};

export const builtInLookup = (builtIns: BuiltInPrice[]): BuiltInOf => {
  const byIdentity = new Map<string, BuiltInPrice>();
  const byPriceKey = new Map<string, BuiltInPrice>();
  builtIns.forEach((price) => {
    const identity = identityOf(price);
    if (byIdentity.has(identity)) return;
    byIdentity.set(identity, price);
    const key = priceKeyOf(price);
    if (!byPriceKey.has(key)) byPriceKey.set(key, price);
  });
  return ({ model, provider }) => {
    const row = { model, provider: canonicalProviderOf(provider) };
    const vendorKey = vendorPriceKeyOf(row);
    const vendorPrice = vendorKey ? byPriceKey.get(vendorKey) : undefined;
    const gatewayPrice = byPriceKey.get(identityOf(row));
    return (
      byIdentity.get(identityOf(row)) ??
      byPriceKey.get(priceKeyOf(row)) ??
      (vendorPrice &&
      gatewayPrice &&
      replacesVendorPrice(gatewayPrice, vendorPrice)
        ? gatewayPrice
        : vendorPrice)
    );
  };
};

const pricesOf = (rates: ModelPriceRates | null) => {
  const prices: Partial<Record<PriceField, string>> = {};
  PRICE_FIELDS.forEach((field) => {
    const price = rates?.[field];
    if (price) {
      prices[field] = price;
    }
  });
  return prices;
};

// The catalog sends a built-in base as rates, without the name its price file
// gives it, so it is filed under the entry's own name: the name the entry's
// spans are priced by.
const builtInPriceOf = (
  entry: ModelPriceCatalogEntry,
): BuiltInPrice | undefined =>
  entry.built_in
    ? {
        model: entry.model,
        provider: entry.provider,
        mode: entry.mode ?? undefined,
        ...pricesOf(entry.built_in),
      }
    : undefined;

// The modes the backend bills with its per-second and per-character calculators, once the price file gives such a
// price. The catalog doesn't send that price, but a built-in price of one of these with no token price has it.
const BILLED_PER_MODE: Record<string, PricedFieldUnit> = {
  video_generation: "second",
  audio_speech: "character",
};

const unitBilledPer = (
  mode: string | null | undefined,
  rates: Partial<Record<PriceField, string | null>>,
): PricedFieldUnit | undefined => {
  const unit =
    mode && Object.prototype.hasOwnProperty.call(BILLED_PER_MODE, mode)
      ? BILLED_PER_MODE[mode]
      : undefined;
  return PRICE_FIELDS.some((field) => Number(rates[field]) > 0)
    ? undefined
    : unit;
};

const billedPerOf = (
  entry: ModelPriceCatalogEntry,
): PricedFieldUnit | undefined =>
  entry.built_in ? unitBilledPer(entry.mode, entry.built_in) : undefined;

export const builtInsOf = (entries: CatalogEntry[]): BuiltInPrice[] =>
  entries.flatMap((entry) => (entry.builtIn ? [entry.builtIn] : []));

export const catalogEntriesOf = (
  entries: ModelPriceCatalogEntry[],
): CatalogEntry[] => {
  const catalog = entries.map((entry): CatalogEntry => {
    const row = entry.row ?? undefined;
    const identity = identityOf(entry);
    const billedPer = billedPerOf(entry);
    return {
      // Keyed by model and provider, not by row, so a default that gets
      // overridden keeps its table row (and focus) instead of remounting.
      key: entry.type === "alias" ? `alias:${identity}` : identity,
      model: entry.model,
      provider: entry.provider,
      type: entry.type,
      mode: entry.mode ?? undefined,
      builtIn: builtInPriceOf(entry),
      row,
      prices: pricesOf(entry.prices),
      ...(entry.alias_prices && { aliasPrices: pricesOf(entry.alias_prices) }),
      ...(entry.priced_by && { pricedBy: entry.priced_by }),
      ...(billedPer && { billedPer }),
      lastUpdatedAt: row?.last_updated_at ?? row?.created_at ?? undefined,
    };
  });
  const builtInOfRow = builtInLookup(builtInsOf(catalog));
  const rowTypes = new Map(
    catalog.flatMap((entry) =>
      entry.row ? [[identityOf(entry.row), entry.type] as const] : [],
    ),
  );
  catalog.forEach((entry) => {
    if (entry.row?.kind === "alias" && builtInOfRow(entry.row)) {
      entry.shadowsBuiltIn = true;
    }
    const pricedByType =
      entry.pricedBy && rowTypes.get(identityOf(entry.pricedBy));
    if (pricedByType) entry.pricedByType = pricedByType;
  });
  return catalog;
};

// The catalog lists the organization's rows first, in the list's order (by
// model and provider), so a save sends them back in the order the backend
// numbers them in its errors.
export const organizationListOf = ({
  version,
  entries,
  fields,
  built_in_fields,
}: ModelPriceCatalog): ModelPriceList => ({
  version,
  rows: entries.flatMap(({ row }) => (row ? [row] : [])),
  fields,
  built_in_fields,
});

export interface AppliedRate {
  rate: string;
  viaAlias: boolean;
}

type AliasTarget = NonNullable<ModelPriceRow["alias_of"]>;

const pricedLookup = (entries: CatalogEntry[]) => {
  const priced = entries.filter((entry) => entry.row?.kind !== "alias");
  const byIdentity = new Map(priced.map((entry) => [identityOf(entry), entry]));
  const aliases = new Map(
    entries
      .filter((entry) => entry.row?.kind === "alias")
      .map((entry) => [identityOf(entry), entry]),
  );
  // As the backend's resolveAliasTarget: the target on its provider, else an Any provider row of it, else, when the
  // alias leaves the provider to the span, the one provider pricing the target under its exact name.
  const targetOf = (provider: string, target: AliasTarget) => {
    const found =
      byIdentity.get(
        identityOf({
          model: target.model,
          provider: target.provider || provider,
        }),
      ) ?? byIdentity.get(identityOf({ model: target.model, provider: "" }));
    if (found || target.provider) return found;
    const pricing = priced.filter(
      (candidate) => candidate.model === target.model,
    );
    return pricing.length === 1 ? pricing[0] : undefined;
  };
  // The backend follows one alias at most, so a model reached through an alias bills nothing of another alias that
  // prices it.
  const ratesOf = (
    entry?: CatalogEntry,
    followsAlias = true,
  ): ModelPriceRate[] => {
    if (entry?.row) return entry.row.custom_rates ?? [];
    if (!entry?.pricedBy) return [];
    const pricer = byIdentity.get(identityOf(entry.pricedBy));
    if (pricer) return pricer.row?.custom_rates ?? [];
    const alias = followsAlias
      ? aliases.get(identityOf(entry.pricedBy))?.row?.alias_of
      : undefined;
    return alias ? ratesOf(targetOf(entry.provider, alias), false) : [];
  };
  return { targetOf, ratesOf };
};

// A dated name, or a model an Any provider row prices, bills the custom rates of the row that prices it, and an
// alias those of its target, so the rate is looked up there rather than on the entry's own row.
export const appliedRateLookup = (entries: CatalogEntry[]) => {
  const { targetOf, ratesOf } = pricedLookup(entries);
  return (entry: CatalogEntry, fieldKey: string): AppliedRate | undefined => {
    const target = entry.row?.kind === "alias" ? entry.row.alias_of : undefined;
    const rates = target
      ? ratesOf(targetOf(entry.provider, target), false)
      : ratesOf(entry);
    const rate = rates.find((applied) => applied.field_key === fieldKey)?.rate;
    return rate === undefined ? undefined : { rate, viaAlias: Boolean(target) };
  };
};

export interface CopySource {
  // The row the prices come from, so the same row found again, under another spelling or own provider, is one source.
  from: string;
  prices: Partial<Record<PriceField, string>>;
  rates: ModelPriceRate[];
}

export type CopySourceOf = (
  target: AliasTarget,
  provider: string,
) => CopySource | undefined;

// The prices a model on the given provider would bill as an alias of the target: the ones a copy of it starts from.
// A target one of the organization's aliases prices bills its built-in price there, as the backend follows one alias.
export const copySourceLookup = (entries: CatalogEntry[]): CopySourceOf => {
  const { targetOf, ratesOf } = pricedLookup(entries);
  return (target, provider) => {
    const source = target.model.trim() ? targetOf(provider, target) : undefined;
    if (!source) return undefined;
    const from = identityOf(source);
    return source.pricedByType === "alias"
      ? { from, prices: effectivePrices(source.builtIn, undefined), rates: [] }
      : { from, prices: source.prices, rates: ratesOf(source, false) };
  };
};

export const extraFields = (entry: CatalogEntry): PriceField[] =>
  CACHE_FIELDS.filter((field) => entry.prices[field]);

export const ANY_PROVIDER_LABEL = "Any provider";

export const describePricedBy = ({ model, provider }: ModelPriceRowRef) =>
  `Priced by your row ${model} (${provider || ANY_PROVIDER_LABEL})`;

// A default one of the organization's rows prices is listed, and filtered, as that row's type.
export const priceFromTypeOf = (
  entry: Pick<CatalogEntry, "type" | "pricedBy" | "pricedByType">,
): CatalogType =>
  entry.pricedBy && entry.pricedByType ? entry.pricedByType : entry.type;

// A default whose spans one of the organization's rows prices counts as not
// default: it shows the organization's rates.
const isPlainDefault = (entry: CatalogEntry) =>
  entry.type === "default" && !entry.pricedBy;

// Typing a placeholder's words means the empty provider; saved as text it
// would be a provider no span reports.
export const emptyIfLabel = (value: string, label: string) =>
  value.trim().toLowerCase() === label.toLowerCase() ? "" : value;

export interface CatalogFieldFilter {
  field: string;
  operator: string;
  value: string | number;
}

export interface CatalogFilter {
  search?: string;
  filters?: CatalogFieldFilter[];
}

// Filters saved in a link or a browser can name a type by any label it has had, and the names the page shows now.
const TYPE_BY_LABEL: Record<string, string> = {
  default: "default",
  opik: "default",
  override: "override",
  "your price": "override",
  custom: "custom",
  "your model": "custom",
  alias: "alias",
  "same as another model": "alias",
  "not default": NOT_DEFAULT_TYPE,
  "your organization's": NOT_DEFAULT_TYPE,
};

const PRICE_FILTER_FIELDS: Record<string, PriceField> = {
  input_price: "input_price",
  output_price: "output_price",
};

const textOf = (entry: CatalogEntry, field: string): string | undefined => {
  if (field === "provider") return entry.provider;
  if (field === "type") return priceFromTypeOf(entry);
  return undefined;
};

const normalizedValue = (field: string, value: string | number): string => {
  const text = String(value).trim();
  if (field === "provider") {
    return emptyIfLabel(text, ANY_PROVIDER_LABEL);
  }
  if (field === "type") {
    return TYPE_BY_LABEL[text.toLowerCase()] ?? text.toLowerCase();
  }
  return text;
};

const compareNumbers = (
  actual: number,
  operator: string,
  expected: number,
): boolean => {
  switch (operator) {
    case "=":
      return actual === expected;
    case ">":
      return actual > expected;
    case ">=":
      return actual >= expected;
    case "<":
      return actual < expected;
    case "<=":
      return actual <= expected;
    default:
      return true;
  }
};

const matchesNumber = (
  entry: CatalogEntry,
  filter: CatalogFieldFilter,
): boolean => {
  const price = entry.prices[PRICE_FILTER_FIELDS[filter.field]];
  if (!price) return false;
  return compareNumbers(Number(price), filter.operator, Number(filter.value));
};

const matchesFieldFilters = (
  entry: CatalogEntry,
  filters: CatalogFieldFilter[],
): boolean => {
  const byField = new Map<string, CatalogFieldFilter[]>();
  filters.forEach((filter) => {
    byField.set(filter.field, [...(byField.get(filter.field) ?? []), filter]);
  });
  return Array.from(byField.entries()).every(([field, group]) => {
    if (field === "cache_prices") {
      return group.every((filter) =>
        filter.operator === "is_empty"
          ? !extraFields(entry).length
          : extraFields(entry).length > 0,
      );
    }
    if (PRICE_FILTER_FIELDS[field]) {
      return group.every((filter) => matchesNumber(entry, filter));
    }
    const actual = textOf(entry, field);
    if (actual === undefined) return true;
    const matches = (filter: CatalogFieldFilter) => {
      const expected = normalizedValue(field, filter.value);
      if (field !== "type") return expected === actual;
      if (expected === NOT_DEFAULT_TYPE) return !isPlainDefault(entry);
      return expected === "default"
        ? isPlainDefault(entry)
        : expected === actual;
    };
    const included = group.filter((filter) => filter.operator === "=");
    const excluded = group.filter((filter) => filter.operator === "!=");
    return (
      (!included.length || included.some(matches)) &&
      excluded.every((filter) => !matches(filter))
    );
  });
};

const nameRank = (name: string, needle: string): number => {
  const model = name.toLowerCase();
  const bareModel = model.includes("/")
    ? model.slice(model.indexOf("/") + 1)
    : model;
  if (model === needle) return 0;
  if (bareModel === needle) return 1;
  if (model.startsWith(needle) || bareModel.startsWith(needle)) return 2;
  if (model.includes(needle)) return 3;
  return 4;
};

const matchesSearch = (entry: CatalogEntry, needle: string): boolean =>
  !needle ||
  entry.model.toLowerCase().includes(needle) ||
  entry.provider.toLowerCase().includes(needle) ||
  (entry.row?.alias_of?.model ?? "").toLowerCase().includes(needle);

export const filterCatalog = (
  entries: CatalogEntry[],
  filter: CatalogFilter,
): CatalogEntry[] => {
  const needle = (filter.search ?? "").trim().toLowerCase();
  const filters = filter.filters ?? [];
  return entries.filter(
    (entry) =>
      matchesSearch(entry, needle) && matchesFieldFilters(entry, filters),
  );
};

const defaultsLast = (entry: CatalogEntry) =>
  entry.type === "default" ? 1 : 0;

export const SORTABLE_PRICE_COLUMNS = Object.keys(PRICE_FILTER_FIELDS);

// The price the table shows for the entry: an alias shows its target's, and a model billed per second or per
// character none.
const shownPriceOf = (entry: CatalogEntry, field: PriceField) => {
  if (entry.row?.kind === "alias") return entry.aliasPrices?.[field];
  return entry.billedPer ? undefined : entry.prices[field];
};

const byName = (left: CatalogEntry, right: CatalogEntry) =>
  left.model.localeCompare(right.model, undefined, { sensitivity: "base" }) ||
  left.provider.localeCompare(right.provider);

const sortByPrice = (
  entries: CatalogEntry[],
  field: PriceField,
  sign: number,
): CatalogEntry[] => {
  const priceOf = (entry: CatalogEntry) => {
    const price = shownPriceOf(entry, field);
    return price ? Number(price) : undefined;
  };
  return [...entries].sort((left, right) => {
    const leftPrice = priceOf(left);
    const rightPrice = priceOf(right);
    if (leftPrice === undefined || rightPrice === undefined) {
      return (
        Number(leftPrice === undefined) - Number(rightPrice === undefined) ||
        byName(left, right)
      );
    }
    return sign * (leftPrice - rightPrice) || byName(left, right);
  });
};

export const sortCatalog = (
  entries: CatalogEntry[],
  direction: "asc" | "desc",
  search?: string,
  column = "model",
): CatalogEntry[] => {
  const sign = direction === "asc" ? 1 : -1;
  const priceField = PRICE_FILTER_FIELDS[column];
  if (priceField) return sortByPrice(entries, priceField, sign);
  const needle = (search ?? "").trim().toLowerCase();
  return [...entries].sort(
    (left, right) =>
      defaultsLast(left) - defaultsLast(right) ||
      (needle
        ? nameRank(left.model, needle) - nameRank(right.model, needle)
        : 0) ||
      sign *
        left.model.localeCompare(right.model, undefined, {
          sensitivity: "base",
        }) ||
      sign * left.provider.localeCompare(right.provider),
  );
};

export const providersOf = (entries: CatalogEntry[]): string[] => {
  const providers = Array.from(new Set(entries.map((entry) => entry.provider)));
  const named = providers
    .filter(Boolean)
    .sort((left, right) => left.localeCompare(right));
  return providers.includes("") ? [ANY_PROVIDER_LABEL, ...named] : named;
};

const matchRank = (name: string, query: string) => {
  const lower = name.toLowerCase();
  if (lower === query) return 0;
  return lower.startsWith(query) ? 1 : 2;
};

export const matchingNames = (names: string[], typed: string): string[] => {
  const query = typed.trim().toLowerCase();
  if (!query) return names;
  return names
    .filter((name) => name.toLowerCase().includes(query))
    .sort(
      (left, right) =>
        matchRank(left, query) - matchRank(right, query) ||
        left.length - right.length ||
        left.localeCompare(right),
    );
};
