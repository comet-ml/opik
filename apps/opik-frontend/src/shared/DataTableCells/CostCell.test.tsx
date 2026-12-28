import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { CellContext } from "@tanstack/react-table";
import { TooltipProvider } from "@/ui/tooltip";
import { formatCost } from "@/lib/money";
import { traceCostTarget } from "@/shared/CostBreakdown/types";
import { Trace } from "@/types/traces";
import CellWrapper from "./CellWrapper";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import CostCell from "./CostCell";

const { get } = vi.hoisted(() => ({
  get: vi.fn(),
}));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { get, post: vi.fn() } };
});

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => <a>{children}</a>,
}));

const VALUE = "0.4213";

const trace = {
  id: "trace-1",
  project_id: "project-1",
  total_estimated_cost: 0.4213,
} as Trace;

const contextOf = (custom?: object) =>
  ({
    getValue: () => VALUE,
    row: { id: "row-1", original: trace },
    column: { columnDef: { meta: custom ? { custom } : {} } },
    table: { options: { meta: {} } },
  }) as unknown as CellContext<Trace, string>;

const inProviders = (children: React.ReactNode) => (
  <QueryClientProvider client={new QueryClient()}>
    <TooltipProvider>{children}</TooltipProvider>
  </QueryClientProvider>
);

const htmlOf = (children: React.ReactNode) =>
  render(inProviders(children)).container.innerHTML;

// What CostCell rendered before it could open the cost card.
const previousCostCell = (context: CellContext<Trace, string>) => (
  <CellWrapper
    metadata={context.column.columnDef.meta}
    tableMetadata={context.table.options.meta}
  >
    <TooltipWrapper content={formatCost(VALUE, { modifier: "full" })}>
      <span>{formatCost(VALUE)}</span>
    </TooltipWrapper>
  </CellWrapper>
);

const costCell = (context: CellContext<Trace, string>) => (
  <CostCell {...context} />
);

const withTarget = contextOf({ costBreakdownTarget: traceCostTarget });

describe("CostCell", () => {
  beforeEach(() => {
    get.mockReset();
  });

  it("renders what it rendered before for a column without a breakdown target", () => {
    expect(htmlOf(costCell(contextOf()))).toBe(
      htmlOf(previousCostCell(contextOf())),
    );
  });

  it("opens the cost card of the column's target", async () => {
    get.mockResolvedValue({ data: { content: [], total: 0, sortable_by: [] } });
    render(inProviders(costCell(withTarget)));

    fireEvent.pointerEnter(screen.getByText(formatCost(VALUE)), {
      pointerType: "mouse",
    });

    expect(
      await screen.findByText("Estimated cost", {}, { timeout: 2000 }),
    ).toBeTruthy();
    expect(get.mock.calls[0][1].params).toMatchObject({
      project_id: "project-1",
      trace_id: "trace-1",
    });
  });

  it.each([
    [0, "$0.00"],
    [undefined, "N/A"],
  ])("shows a cost of %s as %s", (value, text) => {
    const context = { ...contextOf(), getValue: () => value };
    render(inProviders(costCell(context as never)));

    expect(screen.getByText(text)).toBeInTheDocument();
  });

  it("leaves a group blank when none of its rows has a price", () => {
    const groupOf = (cost: number) =>
      ({
        ...contextOf({ aggregationKey: "cost" }),
        table: { options: { meta: { aggregationMap: { "row-1": { cost } } } } },
      }) as unknown as CellContext<Trace, string>;

    const { container, rerender } = render(
      inProviders(<CostCell.Aggregation {...groupOf(0)} />),
    );
    expect(container.textContent).toBe("");

    rerender(inProviders(<CostCell.Aggregation {...groupOf(2)} />));
    expect(container).toHaveTextContent("$2.00");
  });

  it("shows no dollars in the tooltip of a column that isn't a cost", async () => {
    const row = {
      id: "row-1",
      original: {
        experiment_items: [
          {
            id: "item-1",
            experiment_id: "experiment-1",
            trace_id: "trace-1",
            output: {},
            usage: 1234,
          },
        ],
      },
    };
    const context = {
      ...contextOf({
        accessor: "usage",
        experimentsIds: ["experiment-1"],
        formatter: (value: number) => value.toLocaleString("en-US"),
      }),
      row,
    } as unknown as React.ComponentProps<typeof CostCell.Compare>;
    render(inProviders(<CostCell.Compare {...context} />));

    fireEvent.pointerMove(screen.getByText("1,234"), { pointerType: "mouse" });

    expect(
      await screen.findByRole("tooltip", {}, { timeout: 2000 }),
    ).toHaveTextContent("1,234");
    expect(screen.queryByText("$1234")).not.toBeInTheDocument();
  });
});
