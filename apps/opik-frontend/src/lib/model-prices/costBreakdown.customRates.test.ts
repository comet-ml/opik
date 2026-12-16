import {
  costsMatch,
  groupSpanCosts,
  hasUnitRates,
  priceGroup,
  priceSpan,
  visibleLines,
} from "./costBreakdown";
import type { CostedSpan } from "./costBreakdown";
import type { ModelPriceResolution } from "./types";
import { CUSTOM_RATES, searchLine, videoLine } from "./customRates.fixture";

const usage = (searches: number) => ({
  prompt_tokens: 1000,
  completion_tokens: 500,
  total_tokens: 1500,
  "original_usage.prompt_tokens": 1000,
  "original_usage.completion_tokens": 500,
  "original_usage.total_tokens": 1500,
  "original_usage.video_duration_seconds": 8,
  "original_usage.web_search_requests": searches,
});

const ROW = {
  model: "gpt-4o-video",
  provider: "openai",
  kind: "fixed" as const,
  input_price: "10",
  output_price: "20",
  custom_rates: CUSTOM_RATES,
};

// 1000 input tokens × $10 + 500 output × $20 per 1M, plus 8 seconds × $0.1 and searches × $10 per 1K.
const costOf = (searches: number) => 0.01 + 0.01 + 0.8 + (searches * 10) / 1000;

const resolution = (searches: number): ModelPriceResolution => ({
  model: "gpt-4o-video",
  provider: "openai",
  cost: String(costOf(searches)),
  cost_source: "organization",
  list_version: 3,
  match: { provider: "openai", name_form: "exact", row: ROW },
  lines: [
    { name: "input", rate_per_million: "10", source: "organization" },
    { name: "output", rate_per_million: "20", source: "organization" },
    { name: "cache_read", rate_per_million: "0", source: "none" },
    { name: "cache_write", rate_per_million: "0", source: "none" },
  ],
  unit_lines: [videoLine(8), searchLine(searches)],
});

const span = (searches: number): CostedSpan => ({
  model: "gpt-4o-video",
  provider: "openai",
  usage: usage(searches),
  total_estimated_cost: costOf(searches),
  total_estimated_cost_version: "1.1;o3",
});

describe("priceSpan with custom rates", () => {
  it("adds each custom rate on top of the token lines and adds up to the backend's cost", () => {
    const breakdown = priceSpan(span(3), resolution(3));

    const input = breakdown.lines.find((line) => line.name === "input");
    expect(input?.tokens).toBe(1000);
    expect(costsMatch(input?.cost ?? 0, 0.01)).toBe(true);
    expect(
      breakdown.units.map((unit) => [unit.fieldKey, unit.amount, unit.cost]),
    ).toEqual([
      ["video_duration_seconds", 8, 0.8],
      ["web_search_requests", 3, 0.03],
    ]);
    expect(costsMatch(breakdown.linesTotal, costOf(3))).toBe(true);
    expect(breakdown.addsUp).toBe(true);
    expect(breakdown.freshness.status).toBe("current");
  });

  it("prices the token lines the same with or without custom rates", () => {
    const audioSpan: CostedSpan = {
      ...span(0),
      usage: {
        prompt_tokens: 1000,
        completion_tokens: 500,
        total_tokens: 1500,
        "prompt_tokens_details.audio_tokens": 100,
        "completion_tokens_details.reasoning_tokens": 200,
      },
    };

    const withRates = priceSpan(audioSpan, resolution(3));
    const withoutRates = priceSpan(audioSpan, {
      ...resolution(3),
      unit_lines: undefined,
    });

    expect(withRates.lines).toEqual(withoutRates.lines);
    expect(withRates.hints).toEqual(["audio", "reasoning"]);
    expect(
      costsMatch(withRates.linesTotal, withoutRates.linesTotal + 0.8 + 0.03),
    ).toBe(true);
  });

  it("has no custom rate lines when the backend sends none", () => {
    const breakdown = priceSpan(span(0), {
      ...resolution(0),
      cost: "0.02",
      unit_lines: undefined,
    });

    expect(breakdown.units).toEqual([]);
    expect(breakdown.addsUp).toBe(true);
  });

  it("hides empty token lines when only a custom rate bills the span", () => {
    const breakdown = priceSpan(
      { ...span(0), usage: {}, total_estimated_cost: 0.8 },
      { ...resolution(0), cost: "0.8", unit_lines: [videoLine(8)] },
    );

    expect(visibleLines(breakdown.lines, breakdown.units)).toEqual([]);
    expect(visibleLines(breakdown.lines).map((line) => line.name)).toEqual([
      "input",
      "output",
    ]);
    expect(breakdown.addsUp).toBe(true);
  });
});

describe("hasUnitRates", () => {
  it("is true when the row the backend charges carries custom rates", () => {
    expect(hasUnitRates({ ...resolution(0), unit_lines: null })).toBe(true);
    expect(
      hasUnitRates({
        match: {
          provider: "openai",
          name_form: "exact",
          row: {
            model: "video-alias",
            kind: "alias",
            alias_of: { model: "gpt-4o-video" },
          },
          target_row: ROW,
        },
      }),
    ).toBe(true);
  });

  it("is true when the backend sends a custom rate line", () => {
    expect(hasUnitRates({ match: null, unit_lines: [searchLine(1)] })).toBe(
      true,
    );
  });

  it("is false for a row whose rates only change a token slice's rate inside the token cost", () => {
    const slicesOnly = {
      match: {
        provider: "openai",
        name_form: "exact",
        row: {
          ...ROW,
          custom_rates: [
            { field_key: "audio_input_tokens", rate: "40" },
            { field_key: "audio_output_tokens", rate: "80" },
            { field_key: "reasoning_tokens", rate: "8" },
          ],
        },
      },
    };
    expect(hasUnitRates(slicesOnly)).toBe(false);
    expect(
      hasUnitRates({
        match: {
          ...slicesOnly.match,
          row: {
            ...slicesOnly.match.row,
            custom_rates: [
              ...slicesOnly.match.row.custom_rates,
              { field_key: "web_search_requests", rate: "10" },
            ],
          },
        },
      }),
    ).toBe(true);
  });

  it("is false for a row without them", () => {
    expect(
      hasUnitRates({
        match: {
          provider: "openai",
          name_form: "exact",
          row: { ...ROW, custom_rates: [] },
        },
        unit_lines: [],
      }),
    ).toBe(false);
    expect(hasUnitRates({ match: null })).toBe(false);
  });
});

describe("priceGroup with custom rates", () => {
  const group = (spans: CostedSpan[]) => groupSpanCosts(spans).groups[0];

  it("charges each span for its own usage and adds the charges up by field", () => {
    const breakdown = priceGroup(group([span(3), span(5)]), resolution(3), [
      resolution(3),
      resolution(5),
    ]);

    const search = breakdown.units.find(
      (unit) => unit.fieldKey === "web_search_requests",
    );
    expect(search?.amount).toBe(8);
    expect(costsMatch(search?.cost ?? 0, 0.08)).toBe(true);
    const input = breakdown.lines.find((line) => line.name === "input");
    expect(input?.tokens).toBe(2000);
    expect(costsMatch(breakdown.today, costOf(3) + costOf(5))).toBe(true);
    expect(breakdown.changedSpans).toBe(0);
    expect(breakdown.unexplainedSpans).toBe(0);
  });

  it("leaves custom rates out without each span's prices", () => {
    const breakdown = priceGroup(group([span(3)]), resolution(3));

    expect(breakdown.units).toEqual([]);
  });
});
