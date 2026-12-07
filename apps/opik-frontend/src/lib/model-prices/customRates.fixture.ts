import type { ModelPriceRate, ModelPriceUnitLine } from "./types";

export const CUSTOM_RATES: ModelPriceRate[] = [
  { field_key: "audio_input_tokens", rate: "40" },
  { field_key: "web_search_requests", rate: "10" },
];

export const audioInputLine = (
  overrides: Partial<ModelPriceUnitLine> = {},
): ModelPriceUnitLine => ({
  field_key: "audio_input_tokens",
  label: "Audio input tokens",
  unit: "token",
  rate: "40",
  rate_per: 1_000_000,
  part_of: "input",
  amount: 100,
  billed: 100,
  cost: "0.004",
  text_credit: "0.001",
  capped: false,
  ...overrides,
});

export const searchLine = (searches: number): ModelPriceUnitLine => ({
  field_key: "web_search_requests",
  label: "Web searches",
  unit: "request",
  rate: "10",
  rate_per: 1000,
  part_of: "none",
  amount: searches,
  billed: searches,
  cost: String((searches * 10) / 1000),
  text_credit: "0",
  capped: false,
});
