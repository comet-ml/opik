import {
  costsMatch,
  hasCustomRates,
  priceGroup,
  priceSpan,
  visibleLines,
} from "./costBreakdown";
import type { CostedSpan, ModelCostGroup } from "./costBreakdown";
import type { ModelPriceResolution, ModelPriceUnitLine } from "./types";

const usage = (searches: number) => ({
  prompt_tokens: 1000,
  completion_tokens: 500,
  total_tokens: 1500,
  "original_usage.prompt_tokens": 1000,
  "original_usage.completion_tokens": 500,
  "original_usage.total_tokens": 1500,
  "original_usage.audio_input_tokens": 100,
  "original_usage.web_search_requests": searches,
});

const AUDIO: ModelPriceUnitLine = {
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
};

const searchLine = (searches: number): ModelPriceUnitLine => ({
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

const ROW = {
  model: "gpt-4o-audio",
  provider: "openai",
  kind: "fixed" as const,
  input_price: "10",
  output_price: "20",
  custom_rates: [
    { field_key: "audio_input_tokens", rate: "40" },
    { field_key: "web_search_requests", rate: "10" },
  ],
};

// 900 text input tokens × $10 + 500 output × $20 + 100 audio × $40 per 1M, plus searches × $10 per 1K.
const costOf = (searches: number) =>
  0.009 + 0.01 + 0.004 + (searches * 10) / 1000;

const resolution = (searches: number): ModelPriceResolution => ({
  model: "gpt-4o-audio",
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
  unit_lines: [AUDIO, searchLine(searches)],
});

const span = (searches: number): CostedSpan => ({
  model: "gpt-4o-audio",
  provider: "openai",
  usage: usage(searches),
  total_estimated_cost: costOf(searches),
  total_estimated_cost_version: "1.1;o3",
});

describe("priceSpan with custom rates", () => {
  it("bills carved tokens at their own rate and adds up to the backend's cost", () => {
    const breakdown = priceSpan(span(3), resolution(3));

    const input = breakdown.lines.find((line) => line.name === "input");
    expect(input?.tokens).toBe(900);
    expect(input?.carved).toBe(100);
    expect(costsMatch(input?.cost ?? 0, 0.009)).toBe(true);
    expect(breakdown.units.map((unit) => [unit.fieldKey, unit.cost])).toEqual([
      ["audio_input_tokens", 0.004],
      ["web_search_requests", 0.03],
    ]);
    expect(costsMatch(breakdown.linesTotal, costOf(3))).toBe(true);
    expect(breakdown.addsUp).toBe(true);
    expect(breakdown.freshness.status).toBe("current");
  });

  it("takes nothing out of a side the backend didn't carve from", () => {
    const textOnly = {
      ...resolution(0),
      cost: String(0.01 + 0.01 + 0.004),
      unit_lines: [{ ...AUDIO, text_credit: "0" }],
    };

    const breakdown = priceSpan(span(0), textOnly);

    const input = breakdown.lines.find((line) => line.name === "input");
    expect(input?.tokens).toBe(1000);
    expect(input?.carved).toBeUndefined();
    expect(breakdown.units[0].carved).toBe(false);
    expect(breakdown.addsUp).toBe(true);
  });

  it("marks a slice still at Opik's rate as built-in", () => {
    const breakdown = priceSpan(span(0), {
      ...resolution(0),
      unit_lines: [AUDIO, { ...AUDIO, source: "built_in" }],
    });

    expect(breakdown.units.map((unit) => unit.builtIn)).toEqual([false, true]);
    expect(breakdown.units[0].carved).toBe(true);
  });

  it("has no custom rate lines when the backend sends none", () => {
    const breakdown = priceSpan(span(0), {
      ...resolution(0),
      cost: "0.02",
      unit_lines: undefined,
    });

    expect(breakdown.units).toEqual([]);
    expect(breakdown.lines.some((line) => line.carved)).toBe(false);
  });
});

describe("hasCustomRates", () => {
  it("is true when the row the backend charges carries custom rates", () => {
    expect(hasCustomRates({ ...resolution(0), unit_lines: null })).toBe(true);
    expect(
      hasCustomRates({
        match: {
          provider: "openai",
          name_form: "exact",
          row: {
            model: "audio-alias",
            kind: "alias",
            alias_of: { model: "gpt-4o-audio" },
          },
          target_row: ROW,
        },
      }),
    ).toBe(true);
  });

  it("is false for a row without them", () => {
    expect(
      hasCustomRates({
        match: {
          provider: "openai",
          name_form: "exact",
          row: { ...ROW, custom_rates: [] },
        },
      }),
    ).toBe(false);
    expect(hasCustomRates({ match: null })).toBe(false);
  });

  it("is false when the only lines are built-in slices", () => {
    expect(
      hasCustomRates({
        match: null,
        unit_lines: [{ ...AUDIO, source: "built_in" }],
      }),
    ).toBe(false);
  });
});

describe("priceGroup with custom rates", () => {
  const group = (spans: CostedSpan[]): ModelCostGroup => ({
    key: "gpt-4o-audio|openai",
    model: "gpt-4o-audio",
    provider: "openai",
    spans,
    inputTokens: 0,
    outputTokens: 0,
    cost: spans.reduce(
      (sum, item) => sum + (item.total_estimated_cost ?? 0),
      0,
    ),
  });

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
    expect(input?.tokens).toBe(1800);
    expect(input?.carved).toBe(200);
    expect(costsMatch(breakdown.today, costOf(3) + costOf(5))).toBe(true);
    expect(breakdown.changedSpans).toBe(0);
    expect(breakdown.unexplainedSpans).toBe(0);
  });

  it("marks a field capped when any span ran out of tokens for it", () => {
    const capped = {
      ...resolution(5),
      unit_lines: [{ ...AUDIO, capped: true }, searchLine(5)],
    };

    const breakdown = priceGroup(group([span(3), span(5)]), resolution(3), [
      resolution(3),
      capped,
    ]);

    expect(
      breakdown.units.find((unit) => unit.fieldKey === "audio_input_tokens")
        ?.capped,
    ).toBe(true);
  });

  it("leaves custom rates out without each span's prices", () => {
    const breakdown = priceGroup(group([span(3)]), resolution(3));

    expect(breakdown.units).toEqual([]);
  });
});

describe("priceSpan with a custom rate on a built-in token slice", () => {
  const sliceLine = (
    line: Partial<ModelPriceUnitLine> &
      Pick<ModelPriceUnitLine, "field_key" | "label" | "billed">,
  ): ModelPriceUnitLine => ({
    unit: "token",
    rate: "40",
    rate_per: 1_000_000,
    part_of: "input",
    amount: line.billed,
    cost: "0",
    text_credit: "0",
    capped: false,
    ...line,
  });

  const slicedResolution = (
    cost: number,
    unitLines: ModelPriceUnitLine[],
    inputRate = "10",
  ): ModelPriceResolution => ({
    ...resolution(0),
    cost: String(cost),
    match: {
      provider: "openai",
      name_form: "exact",
      row: {
        ...ROW,
        input_price: inputRate,
        custom_rates: unitLines.map((line) => ({
          field_key: line.field_key,
          rate: line.rate,
        })),
      },
    },
    lines: [
      { name: "input", rate_per_million: inputRate, source: "organization" },
      { name: "output", rate_per_million: "20", source: "organization" },
      { name: "cache_read", rate_per_million: "0", source: "none" },
      { name: "cache_write", rate_per_million: "0", source: "none" },
    ],
    unit_lines: unitLines,
  });

  const openAiSpan = (usage: object, cost: number): CostedSpan => ({
    model: "gpt-4o-audio",
    provider: "openai",
    usage,
    total_estimated_cost: cost,
    total_estimated_cost_version: "1.1;o3",
  });

  it("takes audio and reasoning tokens out of their lines and adds up to the backend's cost", () => {
    // 900 text input × $10 + 100 audio × $40, 300 text output × $20 + 200 reasoning × $30, per 1M.
    const cost = 0.009 + 0.004 + 0.006 + 0.006;
    const priced = slicedResolution(cost, [
      sliceLine({
        field_key: "audio_input_tokens",
        label: "Audio input tokens",
        billed: 100,
        cost: "0.004",
        text_credit: "0.001",
      }),
      sliceLine({
        field_key: "reasoning_tokens",
        label: "Reasoning tokens",
        part_of: "output",
        rate: "30",
        billed: 200,
        cost: "0.006",
        text_credit: "0.004",
      }),
    ]);

    const breakdown = priceSpan(
      openAiSpan(
        {
          prompt_tokens: 1000,
          completion_tokens: 500,
          total_tokens: 1500,
          "prompt_tokens_details.audio_tokens": 100,
          "completion_tokens_details.reasoning_tokens": 200,
        },
        cost,
      ),
      priced,
    );

    const input = breakdown.lines.find((line) => line.name === "input");
    const output = breakdown.lines.find((line) => line.name === "output");
    expect([input?.tokens, input?.carved]).toEqual([900, 100]);
    expect([output?.tokens, output?.carved]).toEqual([300, 200]);
    expect(breakdown.units.map((unit) => unit.fieldKey)).toEqual([
      "audio_input_tokens",
      "reasoning_tokens",
    ]);
    expect(costsMatch(breakdown.linesTotal, cost)).toBe(true);
    expect(breakdown.addsUp).toBe(true);
    expect(breakdown.freshness.status).toBe("current");
  });

  it("bills a slice on top of a count the provider reports as text only", () => {
    // 900 text input × $10 + 100 audio × $40 + 500 output × $20, per 1M.
    const cost = 0.009 + 0.004 + 0.01;
    const priced = slicedResolution(cost, [
      sliceLine({
        field_key: "audio_input_tokens",
        label: "Audio input tokens",
        billed: 100,
        cost: "0.004",
      }),
    ]);

    const breakdown = priceSpan(
      openAiSpan(
        {
          prompt_tokens: 1000,
          completion_tokens: 500,
          total_tokens: 1500,
          "prompt_tokens_details.audio_tokens": 100,
          "prompt_tokens_details.text_tokens": 900,
        },
        cost,
      ),
      priced,
    );

    const input = breakdown.lines.find((line) => line.name === "input");
    expect([input?.tokens, input?.carved]).toEqual([900, undefined]);
    expect(breakdown.addsUp).toBe(true);
  });

  it("bills video seconds on top of the tokens", () => {
    // 1000 input × $10 + 500 output × $20 per 1M, plus 8 seconds × $0.10.
    const cost = 0.01 + 0.01 + 0.8;
    const priced = slicedResolution(cost, [
      sliceLine({
        field_key: "video_duration_seconds",
        label: "Video seconds",
        unit: "second",
        rate: "0.1",
        rate_per: 1,
        part_of: "none",
        billed: 8,
        cost: "0.8",
      }),
    ]);

    const breakdown = priceSpan(
      openAiSpan(
        { prompt_tokens: 1000, completion_tokens: 500, total_tokens: 1500 },
        cost,
      ),
      priced,
    );

    expect(breakdown.lines.some((line) => line.carved)).toBe(false);
    expect(breakdown.units.map((unit) => [unit.fieldKey, unit.cost])).toEqual([
      ["video_duration_seconds", 0.8],
    ]);
    expect(breakdown.addsUp).toBe(true);
  });

  it("hides empty token lines when only a custom rate bills the span", () => {
    const priced = slicedResolution(
      1.6,
      [
        sliceLine({
          field_key: "video_duration_seconds",
          label: "Video seconds",
          unit: "second",
          rate: "0.2",
          rate_per: 1,
          part_of: "none",
          billed: 8,
          cost: "1.6",
        }),
      ],
      "0",
    );

    const breakdown = priceSpan(openAiSpan({}, 1.6), priced);

    expect(visibleLines(breakdown.lines, breakdown.units)).toEqual([]);
    expect(visibleLines(breakdown.lines).map((line) => line.name)).toEqual([
      "input",
      "output",
    ]);
    expect(breakdown.addsUp).toBe(true);
  });

  it("takes carved tokens out of a side whose text rate is 0", () => {
    const priced = slicedResolution(
      0.04,
      [
        sliceLine({
          field_key: "image_tokens",
          label: "Image tokens",
          rate: "10",
          billed: 4000,
          cost: "0.04",
        }),
      ],
      "0",
    );

    const breakdown = priceSpan(
      openAiSpan(
        { prompt_tokens: 10_000, completion_tokens: 0, total_tokens: 10_000 },
        0.04,
      ),
      priced,
    );

    const input = breakdown.lines.find((line) => line.name === "input");
    expect([input?.tokens, input?.carved]).toEqual([6000, 4000]);
    expect(breakdown.addsUp).toBe(true);
  });

  it("takes nothing out of a text-only count whose text rate is 0", () => {
    const priced = slicedResolution(
      0.04,
      [
        sliceLine({
          field_key: "image_tokens",
          label: "Image tokens",
          rate: "10",
          billed: 4000,
          cost: "0.04",
        }),
      ],
      "0",
    );

    const breakdown = priceSpan(
      openAiSpan(
        {
          prompt_tokens: 10_000,
          completion_tokens: 0,
          total_tokens: 10_000,
          "prompt_tokens_details.text_tokens": 6000,
        },
        0.04,
      ),
      priced,
    );

    const input = breakdown.lines.find((line) => line.name === "input");
    expect([input?.tokens, input?.carved]).toEqual([6000, undefined]);
  });
});
