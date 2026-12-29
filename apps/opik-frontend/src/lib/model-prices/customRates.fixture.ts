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

// The rate per 1M tokens an organization row sets for a token slice, and the tokens of a span billed at it.
export const sliceLine = (
  field_key: string,
  label: string,
  rate: number,
  amount: number,
): ModelPriceUnitLine => ({
  field_key,
  label,
  unit: "token",
  rate: String(rate),
  rate_per: 1_000_000,
  amount,
  cost: String((amount * rate) / 1_000_000),
});

export const AUDIO_SPAN_USAGE = {
  prompt_tokens: 2000,
  completion_tokens: 1000,
  total_tokens: 3000,
  "prompt_tokens_details.audio_tokens": 500,
  "completion_tokens_details.audio_tokens": 200,
  "completion_tokens_details.reasoning_tokens": 300,
};

// 1500 text input × $2.50 + 500 audio input × $40 + 500 text output × $10 + 200 audio output × $80 + 300 reasoning ×
// $30, per 1M tokens.
export const AUDIO_SPAN_COST = 0.05375;

export const audioSliceLines = (): ModelPriceUnitLine[] => [
  sliceLine("audio_input_tokens", "Audio input tokens", 40, 500),
  sliceLine("audio_output_tokens", "Audio output tokens", 80, 200),
  sliceLine("reasoning_tokens", "Reasoning tokens", 30, 300),
];
