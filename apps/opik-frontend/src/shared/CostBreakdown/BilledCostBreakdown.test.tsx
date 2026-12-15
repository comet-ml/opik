import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import {
  ModelPriceResolution,
  ModelPriceResolveRequest,
} from "@/lib/model-prices";
import SpanCostBreakdown from "./SpanCostBreakdown";

const { resolve } = vi.hoisted(() => ({ resolve: vi.fn() }));

vi.mock("@/api/model-prices/useModelPriceResolve", () => ({
  default: (request: ModelPriceResolveRequest) => resolve(request),
}));

vi.mock("@/api/model-prices/useBuiltInPrices", () => ({
  default: () => ({
    data: [{ model: "gpt-4o-2024-08-06", provider: "openai" }],
  }),
}));

const BUILT_IN = "1.1;ba80147cf";

const resolutionOf = (
  input: string,
  output: string,
  change: Partial<ModelPriceResolution>,
): ModelPriceResolution => ({
  model: "gpt-4o-2024-08-06",
  provider: "openai",
  cost: "0",
  cost_source: "organization",
  list_version: 90,
  match: {
    provider: "openai",
    name_form: "exact",
    row: {
      model: "gpt-4o-2024-08-06",
      provider: "openai",
      kind: "fixed",
      input_price: input,
      output_price: output,
    },
  },
  lines: [
    { name: "input", rate_per_million: input, source: "organization" },
    { name: "output", rate_per_million: output, source: "organization" },
  ],
  ...change,
});

const TODAY = resolutionOf("2", "8", {
  cost: "0.00021",
  cost_version: "1.1;o90",
});

const BUILT_IN_TODAY = resolutionOf("2.5", "10", {
  cost: "0.0002625",
  cost_source: "built_in",
  list_version: 0,
  match: { provider: "openai", name_form: "exact" },
});

const span = {
  id: "span-1",
  model: "gpt-4o-2024-08-06",
  provider: "openai",
  usage: { prompt_tokens: 25, completion_tokens: 20, total_tokens: 45 },
  total_estimated_cost: 0.000223125,
  total_estimated_cost_version: "1.1;o89",
};

const answer = (
  today: ModelPriceResolution,
  billed: Record<number, ModelPriceResolution>,
) =>
  resolve.mockImplementation((request: ModelPriceResolveRequest) => ({
    data:
      request.list_version === undefined ? today : billed[request.list_version],
    isPending: false,
  }));

describe("SpanCostBreakdown after a price change", () => {
  beforeEach(() => {
    resolve.mockReset();
  });

  it("lists the rates the span was billed at, adding up to its cost, and today's cost apart", () => {
    answer(TODAY, {
      89: resolutionOf("2.125", "8.5", {
        cost: "0.000223125",
        list_version: 89,
        cost_version: "1.1;o89",
      }),
    });
    render(<SpanCostBreakdown span={span} />);

    expect(resolve).toHaveBeenCalledWith(
      expect.objectContaining({ list_version: 89 }),
    );
    expect(
      screen.getByText("This span ran at these prices. They've changed since."),
    ).toBeTruthy();
    expect(screen.getByText("$0.000053125")).toBeTruthy();
    expect(screen.getByText("$0.00017")).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since this span ran (price list v89 → v90). This span would cost $0.00021 at today's prices.",
      ),
    ).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });

  it("lists today's built-in rates as billed while the built-in prices are the same", () => {
    answer(TODAY, { 0: { ...BUILT_IN_TODAY, cost_version: BUILT_IN } });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          total_estimated_cost: 0.0002625,
          total_estimated_cost_version: BUILT_IN,
        }}
      />,
    );

    expect(resolve).toHaveBeenCalledWith(
      expect.objectContaining({ list_version: 0 }),
    );
    expect(
      screen.getByText("This span ran at these prices. They've changed since."),
    ).toBeTruthy();
    expect(screen.getByText("$0.0000625")).toBeTruthy();
    expect(screen.getByText("$0.0002")).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since this span ran (built-in prices → price list v90). This span would cost $0.00021 at today's prices.",
      ),
    ).toBeTruthy();
  });

  it("says built-in prices changed when the span's built-in prices are gone", () => {
    answer(TODAY, {
      0: { ...BUILT_IN_TODAY, cost_version: "1.1;b0000beef" },
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          total_estimated_cost: 0.0003,
          total_estimated_cost_version: BUILT_IN,
        }}
      />,
    );

    expect(
      screen.getByText(
        "These are today's prices. This span ran at different ones.",
      ),
    ).toBeTruthy();
    expect(
      screen.getByText(
        "Built-in prices changed since this span ran (built-in prices → price list v90). The rates below are today's: this span would cost $0.00021 now.",
      ),
    ).toBeTruthy();
    expect(screen.getByText("$0.00005")).toBeTruthy();
  });
});
