import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { ModelPriceResolution } from "@/lib/model-prices";
import { TooltipProvider } from "@/ui/tooltip";
import SpanCostBreakdown from "./SpanCostBreakdown";
import ThreadCostBreakdown from "./ThreadCostBreakdown";

const { resolve, threadSpans } = vi.hoisted(() => ({
  resolve: vi.fn(),
  threadSpans: vi.fn(),
}));

vi.mock("@/api/model-prices/useModelPriceResolve", () => ({
  default: (request: unknown) => resolve(request),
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
    expect(
      screen.getByText("Prices used when this span ran. Still current."),
    ).toBeTruthy();
    expect(screen.getByText("Override")).toBeTruthy();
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

    expect(screen.queryByText(/Still current/)).toBeNull();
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

    expect(
      screen.getByText("Today's prices. Changed since it ran."),
    ).toBeTruthy();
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

    expect(
      screen.getByText("Today's prices. Changed since it ran."),
    ).toBeTruthy();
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

    expect(
      screen.getByText("Prices used when this span ran. Still current."),
    ).toBeTruthy();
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

    expect(
      screen.getByText("Today's prices. Changed since they ran."),
    ).toBeTruthy();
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

    expect(
      screen.getByText("Prices used when these spans ran. Still current."),
    ).toBeTruthy();
    expect(screen.getByText("$0.0000216")).toBeTruthy();
  });
});
