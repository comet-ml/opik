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

// Custom rates: priced usage keys (audio, video, requests and others) an organization rates per row.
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

// "input" or "output": the units are tokens already counted on that side, billed at the field's rate instead.
export type PricedFieldPartOf = "none" | "input" | "output";

export interface ModelPriceFieldDef {
  id?: string | null;
  field_key: string;
  label: string;
  category: PricedFieldCategory;
  unit: PricedFieldUnit;
  rate_per: number;
  part_of: PricedFieldPartOf;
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

export interface ModelPriceResolveRequest {
  model: string;
  provider?: string | null;
  usage?: Record<string, number>;
}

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
  match?: ModelPriceMatch | null;
  lines: ModelPriceResolutionLine[];
  // What each custom rate added; absent when none applied.
  unit_lines?: ModelPriceUnitLine[] | null;
}

// One custom rate's charge on a span, as the backend added it to the cost.
export interface ModelPriceUnitLine {
  field_key: string;
  label: string;
  unit: PricedFieldUnit;
  // USD per rate_per units.
  rate: string;
  rate_per: number;
  part_of: PricedFieldPartOf;
  // What the usage carries under the key.
  amount: number;
  // What was billed at the rate: less than amount when a carve-out ran out of tokens.
  billed: number;
  // billed × rate ÷ rate_per, in USD.
  cost: string;
  // What the carved tokens had cost as text, taken off the token cost, in USD.
  text_credit: string;
  capped: boolean;
}

export interface ModelPriceResolveBatch {
  items: ModelPriceResolveRequest[];
}

export interface ModelPriceResolutions {
  items: ModelPriceResolution[];
}
