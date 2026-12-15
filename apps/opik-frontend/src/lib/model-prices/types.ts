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
  created_at?: string | null;
  created_by?: string | null;
  last_updated_at?: string | null;
  last_updated_by?: string | null;
}

export interface ModelPriceList {
  version: number;
  rows: ModelPriceRow[];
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
}

export interface ModelPriceReplace {
  rows: ModelPriceRow[];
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
  warnings: ModelPriceProblem[];
}

export type ModelPriceHistoryAction = "created" | "updated" | "deleted";

export interface ModelPriceHistoryEntry {
  list_version: number;
  row_id: string;
  action: ModelPriceHistoryAction;
  before?: ModelPriceRow | null;
  after?: ModelPriceRow | null;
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
}
