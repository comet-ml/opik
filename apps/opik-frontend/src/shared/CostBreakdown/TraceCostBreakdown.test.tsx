import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen, within } from "@testing-library/react";
import { Span, SPAN_TYPE } from "@/types/traces";
import TraceCostBreakdown from "./TraceCostBreakdown";

vi.mock("./useTraceCostSpans", () => ({
  default: ({ spans = [] }: { spans?: Span[] }) => ({
    spans: spans.filter((span) => (span.total_estimated_cost ?? 0) > 0),
    isPending: false,
    isError: false,
    isTruncated: false,
  }),
}));

vi.mock("./ModelCostBreakdown", () => ({
  default: () => null,
}));

vi.mock("@/api/model-prices/useModelPriceResolve", () => ({
  default: () => ({ data: undefined }),
}));

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (state: Record<string, unknown>) => unknown) =>
    selector({ CollaboratorsTab: null }),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveWorkspaceName: () => "my-workspace",
}));

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => <a>{children}</a>,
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

const unpricedSection = () => screen.queryByTestId("trace-cost-unpriced");

describe("TraceCostBreakdown unpriced spans", () => {
  it("lists each unpriced model once, leaving out priced, free and non-LLM spans", () => {
    renderBreakdown([
      span({ model: "gpt-4o-mini", total_estimated_cost: 0.0005 }),
      span({ model: "free-model", total_estimated_cost: 0 }),
      span({ model: "a-tool", type: SPAN_TYPE.tool }),
      span({ model: "stg-test-unknown-xyz" }),
      span({ model: "stg-test-unknown-xyz" }),
      span({ model: "gpt-4o", provider: undefined }),
    ]);

    const section = within(unpricedSection()!);
    expect(section.getByText("3 LLM spans have no price:")).toBeTruthy();
    expect(
      section.getAllByRole("listitem").map((item) => item.textContent),
    ).toEqual([
      "stg-test-unknown-xyz (acme)",
      "gpt-4o (no provider, so Opik can't look up a built-in price)",
    ]);
  });

  it("counts every unpriced span but names a model shared by all of them once", () => {
    renderBreakdown([
      span({ model: "gpt-4o-mini", total_estimated_cost: 0.0005 }),
      span({ model: "stg-test-unknown-xyz", provider: " " }),
      span({ model: "stg-test-unknown-xyz", provider: "" }),
    ]);

    const section = within(unpricedSection()!);
    expect(
      section.getByText(
        "2 LLM spans have no price: stg-test-unknown-xyz (no provider, so Opik can't look up a built-in price).",
      ),
    ).toBeTruthy();
    expect(section.queryByRole("listitem")).toBeNull();
  });

  it("leaves the Cost center link to the card's footer", () => {
    renderBreakdown([span({ model: "stg-test-unknown-xyz" })]);

    expect(unpricedSection()).toBeTruthy();
    expect(screen.queryByText("Add a price in the Cost center")).toBeNull();
  });

  it("adds nothing when every LLM span has a cost or the spans aren't loaded", () => {
    const { unmount } = renderBreakdown([
      span({ model: "gpt-4o-mini", total_estimated_cost: 0.0005 }),
      span({ model: "free-model", total_estimated_cost: 0 }),
    ]);
    expect(unpricedSection()).toBeNull();
    unmount();

    renderBreakdown(undefined);
    expect(unpricedSection()).toBeNull();
  });
});
