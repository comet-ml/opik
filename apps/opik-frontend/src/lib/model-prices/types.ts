export type ModelPriceKind = "fixed" | "alias";

export type PriceSource = "organization" | "built_in" | "none";

export type PriceField =
  | "input_price"
  | "output_price"
  | "cache_read_price"
  | "cache_write_price";

export const PRICE_FIELDS: PriceField[] = [
  "input_price",
  "output_price",
  "cache_read_price",
  "cache_write_price",
];

export const CACHE_FIELDS: PriceField[] = [
  "cache_read_price",
  "cache_write_price",
];

export interface BuiltInPrice {
  model: string;
  provider: string;
  mode?: string;
  input_price?: string;
  output_price?: string;
  cache_read_price?: string;
  cache_write_price?: string;
}

export type PricedFieldCategory =
  | "audio"
  | "video"
  | "image"
  | "request"
  | "other";

export type PricedFieldUnit =
  | "second"
  | "millisecond"
  | "minute"
  | "character"
  | "image"
  | "frame"
  | "request"
  | "token"
  | "unit";

export interface ModelPriceFieldDef {
  id?: string | null;
  field_key: string;
  label: string;
  category: PricedFieldCategory;
  unit: PricedFieldUnit;
  rate_per: number;
  note?: string | null;
  built_in?: boolean;
  created_at?: string | null;
  created_by?: string | null;
  last_updated_at?: string | null;
  last_updated_by?: string | null;
}

// USD per the field's rate_per units.
export interface ModelPriceRate {
  field_key: string;
  rate: string;
}

export interface ModelPriceAliasOf {
  model: string;
  provider?: string | null;
}

export interface ModelPriceRow {
  id?: string | null;
  model: string;
  provider?: string | null;
  kind: ModelPriceKind;
  input_price?: string | null;
  output_price?: string | null;
  cache_read_price?: string | null;
  cache_write_price?: string | null;
  alias_of?: ModelPriceAliasOf | null;
  note?: string | null;
  // Absent when custom rates are off; left out of a save, the saved rates stay.
  custom_rates?: ModelPriceRate[] | null;
  created_at?: string | null;
  created_by?: string | null;
  last_updated_at?: string | null;
  last_updated_by?: string | null;
}

export interface ModelPriceList {
  version: number;
  rows: ModelPriceRow[];
  // Both absent when custom rates are off for the organization.
  fields?: ModelPriceFieldDef[] | null;
  built_in_fields?: ModelPriceFieldDef[] | null;
  custom_rates_enabled?: boolean;
}

export type CatalogType = "default" | "override" | "custom" | "alias";

export type ModelPriceRates = Record<PriceField, string | null>;

export interface ModelPriceCatalogEntry {
  model: string;
  provider: string;
  type: CatalogType;
  mode: string | null;
  built_in: ModelPriceRates | null;
  prices: ModelPriceRates;
  alias_prices: ModelPriceRates | null;
  row: ModelPriceRow | null;
  priced_by?: ModelPriceRowRef | null;
}

export interface ModelPriceRowRef {
  model: string;
  provider: string;
}

export interface ModelPriceCatalog {
  version: number;
  entries: ModelPriceCatalogEntry[];
  // As on ModelPriceList: absent when custom rates are off for the organization.
  fields?: ModelPriceFieldDef[] | null;
  built_in_fields?: ModelPriceFieldDef[] | null;
  custom_rates_enabled?: boolean;
}

export interface ModelPriceReplace {
  rows: ModelPriceRow[];
  // The whole list of fields after the change; absent keeps the saved fields, empty deletes them.
  fields?: ModelPriceFieldDef[];
  expected_version: number;
}

export interface ModelPriceProblem {
  row?: number | null;
  field?: string | null;
  code: string;
  message: string;
}

export interface ModelPriceProblems {
  errors: ModelPriceProblem[];
  warnings: ModelPriceProblem[];
}

export interface ModelPriceChange {
  before: ModelPriceRow;
  after: ModelPriceRow;
}

export interface ModelPriceReplaceResult {
  version: number;
  saved: boolean;
  created: ModelPriceRow[];
  updated: ModelPriceChange[];
  deleted: ModelPriceRow[];
  unchanged: number;
  fields_created?: ModelPriceFieldDef[] | null;
  fields_updated?: ModelPriceFieldChange[] | null;
  fields_deleted?: ModelPriceFieldDef[] | null;
  warnings: ModelPriceProblem[];
}

export interface ModelPriceFieldChange {
  before: ModelPriceFieldDef;
  after: ModelPriceFieldDef;
}

export type ModelPriceHistoryAction = "created" | "updated" | "deleted";

export type ModelPriceHistoryEntity = "price" | "field";

export interface ModelPriceHistoryEntry {
  list_version: number;
  row_id: string;
  action: ModelPriceHistoryAction;
  // "field" for a priced field's change; absent from servers older than custom rates, which only record prices.
  entity?: ModelPriceHistoryEntity;
  before?: ModelPriceRow | null;
  after?: ModelPriceRow | null;
  before_field?: ModelPriceFieldDef | null;
  after_field?: ModelPriceFieldDef | null;
  created_at: string;
  created_by: string;
}

export interface ModelPriceHistoryPage {
  page: number;
  size: number;
  total: number;
  content: ModelPriceHistoryEntry[];
}

export type ModelPriceResolveRequest = {
  model: string;
  provider?: string | null;
  usage?: Record<string, number>;
  // Prices with the organization's rows as they were at this version; 0 for built-in prices only.
  list_version?: number;
};

export interface ModelPriceResolutionLine {
  name: string;
  rate_per_million: string;
  source: PriceSource;
}

export interface ModelPriceMatch {
  provider: string;
  name_form: string;
  row?: ModelPriceRow | null;
  target_row?: ModelPriceRow | null;
  // How the Cost center lists the row; absent for a built-in price and from older servers.
  type?: CatalogType | null;
}

export interface ModelPriceResolution {
  model: string;
  provider?: string | null;
  cost: string;
  cost_source: PriceSource;
  list_version: number;
  // The total_estimated_cost_version a span priced this way gets; absent from older servers.
  cost_version?: string;
  // For a model with no provider and no price: the providers of the organization's rows for it.
  row_providers?: string[] | null;
  match?: ModelPriceMatch | null;
  lines: ModelPriceResolutionLine[];
  // Only the organization's custom rates, each billed on top of the token cost; built-in audio and reasoning rates
  // stay inside the token cost.
  unit_lines?: ModelPriceUnitLine[] | null;
}

export interface ModelPriceUnitLine {
  field_key: string;
  label: string;
  unit: PricedFieldUnit;
  // USD per rate_per units.
  rate: string;
  rate_per: number;
  amount: number;
  cost: string;
}

export interface ModelPriceResolveBatch {
  items: ModelPriceResolveRequest[];
}

export interface ModelPriceResolutions {
  items: ModelPriceResolution[];
}
