import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { ModelPriceResolution } from "@/lib/model-prices";
import {
  CUSTOM_RATES,
  audioInputLine,
  searchLine,
} from "@/lib/model-prices/customRates.fixture";
import { TooltipProvider } from "@/ui/tooltip";
import SpanCostBreakdown from "./SpanCostBreakdown";
import ThreadCostBreakdown from "./ThreadCostBreakdown";

const { resolve, resolveBatch, threadSpans } = vi.hoisted(() => ({
  resolve: vi.fn(),
  resolveBatch: vi.fn(),
  threadSpans: vi.fn(),
}));

vi.mock("@/api/model-prices/useModelPriceResolve", () => ({
  default: (request: unknown) => resolve(request),
}));

vi.mock("@/api/model-prices/useModelPriceResolveBatch", () => ({
  default: (requests: unknown, options: { enabled?: boolean }) =>
    options?.enabled
      ? resolveBatch(requests)
      : { data: undefined, isPending: true, isError: false },
}));

vi.mock("@/api/model-prices/useBuiltInPrices", () => ({
  default: () => ({
    data: [{ model: "gpt-4.1-mini", provider: "openai" }],
  }),
}));

vi.mock("./useThreadCostSpans", () => ({
  default: () => threadSpans(),
}));

const OVERRIDE: ModelPriceResolution = {
  model: "gpt-4.1-mini",
  provider: "openai",
  cost: "0.0000114",
  cost_source: "organization",
  list_version: 6,
  match: {
    provider: "openai",
    name_form: "exact",
    row: {
      model: "gpt-4.1-mini",
      provider: "openai",
      kind: "fixed",
      input_price: "0.12",
      output_price: "0.6",
    },
  },
  lines: [
    { name: "input", rate_per_million: "0.12", source: "organization" },
    { name: "output", rate_per_million: "0.6", source: "organization" },
    { name: "cache_read", rate_per_million: "0", source: "none" },
    { name: "cache_write", rate_per_million: "0", source: "none" },
  ],
};

const span = {
  id: "span-1",
  model: "gpt-4.1-mini",
  provider: "openai",
  usage: { prompt_tokens: 90, completion_tokens: 1, total_tokens: 91 },
  total_estimated_cost: 0.0000114,
  total_estimated_cost_version: "1.1;o6",
};

describe("SpanCostBreakdown", () => {
  beforeEach(() => {
    resolve.mockReset();
  });

  it("shows the prices the span ran with and exact amounts", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    render(<SpanCostBreakdown span={span} />);

    expect(screen.getByText("$0.0000114")).toBeTruthy();
    expect(screen.getByText("Prices used when this span ran")).toBeTruthy();
    expect(screen.getByText("Override")).toBeTruthy();
    expect(screen.getByText("· Still current")).toBeTruthy();
    expect(screen.getByText("$0.0000108")).toBeTruthy();
    expect(screen.getByText("$0.0000006")).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();

    fireEvent.click(screen.getByText("Calculation details"));

    expect(screen.getByText("prompt_tokens")).toBeTruthy();
    expect(screen.getByText("90 × $0.12 ÷ 1M = $0.0000108")).toBeTruthy();
    expect(resolve).toHaveBeenCalledWith({
      model: "gpt-4.1-mini",
      provider: "openai",
      usage: { prompt_tokens: 90, completion_tokens: 1, total_tokens: 91 },
    });
  });

  it("holds a cached answer back while it is being checked again", () => {
    resolve.mockReturnValue({
      data: OVERRIDE,
      isPending: false,
      isRevalidating: true,
    });
    render(<SpanCostBreakdown span={span} />);

    expect(screen.queryByText("· Still current")).toBeNull();
    expect(screen.queryByText("Calculation details")).toBeNull();
  });

  it("shows a rate with enough decimals to check the cost by hand", () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        model: "claude-sonnet-4-5",
        provider: "anthropic",
        cost: "0.000675",
        lines: [
          { name: "input", rate_per_million: "3", source: "built_in" },
          { name: "output", rate_per_million: "15", source: "built_in" },
          { name: "cache_read", rate_per_million: "0.3", source: "built_in" },
          {
            name: "cache_write",
            rate_per_million: "3.375",
            source: "organization",
          },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          model: "claude-sonnet-4-5",
          provider: "anthropic",
          usage: {
            input_tokens: 0,
            output_tokens: 0,
            cache_creation_input_tokens: 200,
          },
          total_estimated_cost: 0.000675,
        }}
      />,
    );

    expect(screen.getByText("$3.375")).toBeTruthy();
    fireEvent.click(screen.getByText("Calculation details"));
    expect(screen.getByText("200 × $3.375 ÷ 1M = $0.000675")).toBeTruthy();
  });

  it("bills a free row's cached tokens at $0, not at the input rate", () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        cost: "0.0000006",
        match: {
          ...OVERRIDE.match,
          row: { ...OVERRIDE.match!.row!, input_price: "0" },
        },
        lines: [
          { name: "input", rate_per_million: "0", source: "organization" },
          { name: "output", rate_per_million: "0.6", source: "organization" },
          { name: "cache_read", rate_per_million: "0", source: "none" },
          { name: "cache_write", rate_per_million: "0", source: "none" },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: {
            prompt_tokens: 1000,
            completion_tokens: 1,
            "prompt_tokens_details.cached_tokens": 400,
          },
          total_estimated_cost: 0.0000006,
        }}
      />,
    );

    fireEvent.click(screen.getByText("Calculation details"));
    expect(screen.getByText("400 × $0 ÷ 1M = $0.00")).toBeTruthy();
    expect(screen.queryByText(/No cache price/)).toBeNull();
  });

  it("multiplies out a rate with more than 4 decimals in the calculation", () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        cost: "0.000640586",
        match: { provider: "openrouter", name_form: "exact" },
        lines: [
          { name: "input", rate_per_million: "0.640586", source: "built_in" },
          { name: "output", rate_per_million: "1.5039", source: "built_in" },
          { name: "cache_read", rate_per_million: "0.21", source: "built_in" },
          { name: "cache_write", rate_per_million: "0", source: "none" },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: { prompt_tokens: 1000, completion_tokens: 0 },
          total_estimated_cost: 0.000640586,
        }}
      />,
    );

    expect(screen.getByText("$0.6406")).toBeTruthy();
    fireEvent.click(screen.getByText("Calculation details"));
    expect(
      screen.getByText("1,000 × $0.640586 ÷ 1M = $0.000640586"),
    ).toBeTruthy();
  });

  it("says when prices changed since the span ran", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          total_estimated_cost: 0.00002,
          total_estimated_cost_version: "1.1;o4",
        }}
      />,
    );

    expect(screen.getByText("Today's prices")).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since this span ran (price list v4 → v6). The rates below are today's: this span would cost $0.0000114 now.",
      ),
    ).toBeTruthy();
  });

  it("flags lines that don't add up to the backend's cost", () => {
    resolve.mockReturnValue({
      data: { ...OVERRIDE, cost: "0.00002" },
      isPending: false,
    });
    render(
      <SpanCostBreakdown span={{ ...span, total_estimated_cost: 0.00002 }} />,
    );

    expect(screen.getByText(/may not add up exactly/)).toBeTruthy();
  });

  it("doesn't explain a cost the app sent", () => {
    resolve.mockReturnValue({ isPending: true });
    render(
      <SpanCostBreakdown
        span={{ ...span, total_estimated_cost_version: undefined }}
      />,
    );

    expect(
      screen.getByText("Cost sent by your app; Opik didn't estimate it."),
    ).toBeTruthy();
    expect(screen.queryByText("Calculation details")).toBeNull();
  });
});

const renderThread = (cost: number) =>
  render(<ThreadCostBreakdown projectId="p" threadId="t" cost={cost} />, {
    wrapper: TooltipProvider,
  });

const threadOf = (spans: object[]) =>
  threadSpans.mockReturnValue({
    spans,
    isPending: false,
    isError: false,
    isTruncated: false,
    tracesShown: 1,
    tracesTotal: 1,
  });

const changedSpan = {
  ...span,
  total_estimated_cost: 0.00002,
  total_estimated_cost_version: "1.1;o4",
};

describe("ThreadCostBreakdown", () => {
  it("speaks of one span as this span and it", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([changedSpan]);

    renderThread(0.00002);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.getByText("· Changed since it ran")).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since this span ran (price list v4 → v6). The rates below are today's: this span would cost $0.0000114 now.",
      ),
    ).toBeTruthy();
  });

  it("says prices were used when this span ran for a model with one current span", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([span]);

    renderThread(0.0000114);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.getByText("Prices used when this span ran")).toBeTruthy();
    expect(screen.getByText("· Still current")).toBeTruthy();
  });

  it("counts the changed spans of a model with several", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([
      span,
      { ...span, id: "span-2" },
      { ...changedSpan, id: "span-3" },
    ]);

    renderThread(0.0000428);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.getByText("· Changed since they ran")).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since 1 of these 3 spans ran (price list v4 → v6). The rates below are today's: these spans would cost $0.0000342 now.",
      ),
    ).toBeTruthy();
  });

  it("shows a long model name in full on hover", async () => {
    const model = "accounts/acme/models/llama-v3p1-405b-instruct-long-name";
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([{ ...span, model, provider: "fireworks_ai" }]);

    renderThread(0.0000114);
    fireEvent.pointerMove(screen.getByText(model), { pointerType: "mouse" });

    expect(
      await screen.findByRole("tooltip", {}, { timeout: 2000 }),
    ).toHaveTextContent(`${model} · fireworks_ai`);
  });

  it("says the cost came from the app when no span was estimated", () => {
    threadOf([
      {
        ...span,
        total_estimated_cost: 0.002,
        total_estimated_cost_version: "",
      },
    ]);

    renderThread(0.002);

    expect(screen.getByText("1 span with a cost")).toBeTruthy();
    expect(
      screen.getByText("Cost sent by your app; Opik didn't estimate it."),
    ).toBeTruthy();
    expect(screen.queryByText("Model")).toBeNull();
    expect(screen.queryByText(/0 models/)).toBeNull();
  });

  it("groups the thread's spans by model and says when traces were left out", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadSpans.mockReturnValue({
      spans: [
        span,
        { ...span, id: "span-2" },
        {
          ...span,
          id: "span-3",
          model: "claude-haiku-4-5",
          provider: "anthropic",
          usage: { input_tokens: 10, output_tokens: 5 },
          total_estimated_cost: 0.00003,
        },
        {
          ...span,
          id: "span-4",
          total_estimated_cost: 0.001,
          total_estimated_cost_version: "",
        },
      ],
      isPending: false,
      isError: false,
      isTruncated: false,
      tracesShown: 20,
      tracesTotal: 57,
    });

    renderThread(0.0021);

    expect(screen.getByText("4 spans with a cost · 2 models")).toBeTruthy();
    expect(screen.getByText("claude-haiku-4-5")).toBeTruthy();
    expect(screen.getByText("Sent by your app")).toBeTruthy();
    expect(
      screen.getByText("Based on the first 20 of 57 traces with a cost."),
    ).toBeTruthy();

    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.getByText("Prices used when these spans ran")).toBeTruthy();
    expect(screen.getByText("$0.0000216")).toBeTruthy();
  });
});

const AUDIO_LINE = audioInputLine({
  amount: 40,
  billed: 40,
  cost: "0.0016",
  text_credit: "0.0000048",
});

const customRated = (searches: number): ModelPriceResolution => ({
  ...OVERRIDE,
  // 50 text input tokens × $0.12 + 1 output × $0.6 per 1M, plus the custom rates.
  cost: String(0.000006 + 0.0000006 + 0.0016 + (searches * 10) / 1000),
  match: {
    provider: "openai",
    name_form: "exact",
    row: {
      ...OVERRIDE.match!.row!,
      custom_rates: CUSTOM_RATES,
    },
  },
  unit_lines: [AUDIO_LINE, searchLine(searches)],
});

describe("custom rates in the cost breakdown", () => {
  beforeEach(() => {
    resolve.mockReset();
    resolveBatch.mockReset();
  });

  it("shows what each custom rate added to a span", () => {
    const priced = customRated(3);
    resolve.mockReturnValue({ data: priced, isPending: false });
    render(
      <SpanCostBreakdown
        span={{ ...span, total_estimated_cost: Number(priced.cost) }}
      />,
    );

    expect(screen.getByText("Priced on its own")).toBeTruthy();
    expect(screen.getByText("Web searches")).toBeTruthy();
    expect(screen.getByText("3 requests")).toBeTruthy();
    expect(screen.getByText("$10 / 1K requests")).toBeTruthy();
    expect(screen.getByText("$0.03")).toBeTruthy();
    expect(screen.getByText("$40 / 1M tokens")).toBeTruthy();
    expect(screen.getByText("50")).toBeTruthy();
    expect(
      screen.getByText("† Leaves out the tokens a rate below bills instead."),
    ).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();

    fireEvent.click(screen.getByText("Calculation details"));

    expect(screen.getByText("3 × $10 ÷ 1,000 = $0.03")).toBeTruthy();
    expect(
      screen.getByText(
        "Audio input tokens are counted in the input tokens, so they're taken out of that line and billed at this rate instead.",
      ),
    ).toBeTruthy();
  });

  it("says no price applies when the model has none", () => {
    resolve.mockReturnValue({
      data: { ...OVERRIDE, cost: "0", cost_source: "none", match: null },
      isPending: false,
    });
    render(<SpanCostBreakdown span={{ ...span, total_estimated_cost: 0 }} />);

    expect(
      screen.getByText("No price applies to this model today."),
    ).toBeTruthy();
    expect(screen.queryByText("Calculation details")).toBeNull();
  });

  it("shows a model priced only by custom rates without empty token lines", () => {
    resolve.mockReturnValue({
      data: {
        ...customRated(3),
        cost: "0.03",
        lines: [],
        unit_lines: [searchLine(3)],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{ ...span, usage: {}, total_estimated_cost: 0.03 }}
      />,
    );

    expect(screen.getByText("Priced on its own")).toBeTruthy();
    expect(screen.getByText("3 requests")).toBeTruthy();
    expect(screen.queryByText("Rate / 1M tok")).toBeNull();
    expect(
      screen.queryByText("No price applies to this model today."),
    ).toBeNull();
  });

  it("prices a group's spans one by one when the row has custom rates", () => {
    resolve.mockReturnValue({ data: customRated(3), isPending: false });
    resolveBatch.mockReturnValue({
      data: [customRated(3), customRated(5)],
      isPending: false,
      isError: false,
    });
    threadOf([
      { ...span, total_estimated_cost: Number(customRated(3).cost) },
      {
        ...span,
        id: "span-2",
        total_estimated_cost: Number(customRated(5).cost),
      },
    ]);

    renderThread(0.0832);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(resolveBatch).toHaveBeenCalledTimes(1);
    expect(resolveBatch.mock.calls[0][0]).toHaveLength(2);
    expect(screen.getByText("8 requests")).toBeTruthy();
    expect(screen.getByText("Still current", { exact: false })).toBeTruthy();
  });

  it("shows a custom rate on built-in audio tokens as its own line", () => {
    // 50 text input tokens × $0.12 + 1 output × $0.6 per 1M, plus 40 audio tokens × $40 per 1M.
    const cost = 0.000006 + 0.0000006 + 0.0016;
    resolve.mockReturnValue({
      data: {
        ...customRated(0),
        cost: String(cost),
        unit_lines: [AUDIO_LINE],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: {
            prompt_tokens: 90,
            completion_tokens: 1,
            total_tokens: 91,
            "prompt_tokens_details.audio_tokens": 40,
          },
          total_estimated_cost: cost,
        }}
      />,
    );

    expect(screen.getByText("Audio input tokens")).toBeTruthy();
    expect(screen.getByText("40 tokens")).toBeTruthy();
    expect(screen.getByText("50")).toBeTruthy();
    expect(screen.getByText("· Still current")).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });

  it("lists a built-in audio slice next to a custom rate so the lines add up", () => {
    // 50 text input × $0.12, 1 text output × $0.6, 40 audio input × $40 (custom), 10 audio output × $80 (built-in),
    // per 1M.
    const cost = 0.000006 + 0.0000006 + 0.0016 + 0.0008;
    resolve.mockReturnValue({
      data: {
        ...customRated(0),
        cost: String(cost),
        unit_lines: [
          AUDIO_LINE,
          {
            ...AUDIO_LINE,
            field_key: "audio_output_tokens",
            label: "Audio output tokens",
            rate: "80",
            part_of: "output" as const,
            amount: 10,
            billed: 10,
            cost: "0.0008",
            text_credit: "0.000006",
            source: "built_in" as const,
          },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: {
            prompt_tokens: 90,
            completion_tokens: 11,
            total_tokens: 101,
            "prompt_tokens_details.audio_tokens": 40,
            "completion_tokens_details.audio_tokens": 10,
          },
          total_estimated_cost: cost,
        }}
      />,
    );

    expect(screen.getByText("(built-in rate)")).toBeTruthy();
    expect(screen.getByText("$80 / 1M tokens")).toBeTruthy();
    expect(screen.getByText("1")).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });

  it("shows the group's token lines when each span's prices fail to load", () => {
    resolve.mockReturnValue({ data: customRated(3), isPending: false });
    resolveBatch.mockReturnValue({
      data: undefined,
      isPending: false,
      isError: true,
    });
    threadOf([{ ...span, total_estimated_cost: Number(customRated(3).cost) }]);

    renderThread(0.0316);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.queryByText(/Couldn't load/)).toBeNull();
    expect(screen.getByText("Input")).toBeTruthy();
    expect(screen.queryByText("Priced on its own")).toBeNull();
    expect(screen.getByText(/may not add up/)).toBeTruthy();
  });

  it("doesn't price spans one by one for a row without custom rates", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([span]);

    renderThread(0.0000114);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(resolveBatch).not.toHaveBeenCalled();
    expect(screen.queryByText("Priced on its own")).toBeNull();
  });
});
