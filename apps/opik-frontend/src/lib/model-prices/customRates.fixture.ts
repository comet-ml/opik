import type { ModelPriceRate, ModelPriceUnitLine } from "./types";

export const CUSTOM_RATES: ModelPriceRate[] = [
  { field_key: "video_duration_seconds", rate: "0.1" },
  { field_key: "web_search_requests", rate: "10" },
];

export const videoLine = (seconds: number): ModelPriceUnitLine => ({
  field_key: "video_duration_seconds",
  label: "Video seconds",
  unit: "second",
  rate: "0.1",
  rate_per: 1,
  amount: seconds,
  cost: String(seconds / 10),
});

export const searchLine = (searches: number): ModelPriceUnitLine => ({
  field_key: "web_search_requests",
  label: "Web searches",
  unit: "request",
  rate: "10",
  rate_per: 1000,
  amount: searches,
  cost: String((searches * 10) / 1000),
});
