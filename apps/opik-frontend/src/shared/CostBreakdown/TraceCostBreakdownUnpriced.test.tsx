import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { Span, SPAN_TYPE } from "@/types/traces";
import TraceCostBreakdown from "./TraceCostBreakdown";

vi.mock("./useTraceCostSpans", () => ({
  default: () => ({
    spans: [],
    isPending: false,
    isError: false,
    isTruncated: false,
  }),
}));

vi.mock("./ModelCostBreakdown", () => ({
  default: () => <div>model breakdown</div>,
}));

vi.mock("./NoPriceNote", () => ({
  default: ({ spans }: { spans: Pick<Span, "model">[] }) => (
    <div>unpriced: {spans.map(({ model }) => model).join(", ")}</div>
  ),
}));

const span = (change: Partial<Span>) =>
  ({
    id: change.model,
    type: SPAN_TYPE.llm,
    provider: "acme",
    usage: { prompt_tokens: 1000, completion_tokens: 500, total_tokens: 1500 },
    ...change,
  }) as Span;

const renderBreakdown = (spans?: Span[]) =>
  render(
    <TraceCostBreakdown
      projectId="p"
      traceId="t"
      cost={0.0005}
      spans={spans}
    />,
  );

describe("TraceCostBreakdown unpriced spans", () => {
  it("adds a line for the trace's LLM spans that have no price", () => {
    renderBreakdown([
      span({ model: "gpt-4o-mini", total_estimated_cost: 0.0005 }),
      span({ model: "stg-test-unknown-xyz" }),
      span({ model: "free-model", total_estimated_cost: 0 }),
    ]);

    expect(screen.getByText("model breakdown")).toBeTruthy();
    expect(screen.getByTestId("trace-cost-unpriced").textContent).toBe(
      "unpriced: stg-test-unknown-xyz",
    );
  });

  it("adds nothing when every LLM span has a cost or no spans were passed", () => {
    renderBreakdown([
      span({ model: "gpt-4o-mini", total_estimated_cost: 0.0005 }),
    ]);
    expect(screen.queryByTestId("trace-cost-unpriced")).toBeNull();

    renderBreakdown(undefined);
    expect(screen.queryByTestId("trace-cost-unpriced")).toBeNull();
  });
});
