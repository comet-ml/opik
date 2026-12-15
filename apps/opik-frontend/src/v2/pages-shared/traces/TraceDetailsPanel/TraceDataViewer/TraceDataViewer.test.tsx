import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { TooltipProvider } from "@/ui/tooltip";
import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import { Span, SPAN_TYPE, Trace } from "@/types/traces";
import TraceDataViewer from "./TraceDataViewer";

vi.mock("@/shared/CostBreakdown/NoPriceChip", () => ({
  default: ({
    spans,
    scope,
  }: {
    spans: Pick<Span, "model">[];
    scope: string;
  }) =>
    spans.length ? (
      <div data-testid="no-price-chip" data-scope={scope}>
        {spans.map(({ model }) => model).join(", ")}
      </div>
    ) : null,
}));

vi.mock("./DetailsTab", () => ({ default: () => null }));

const usage = { prompt_tokens: 10, completion_tokens: 5, total_tokens: 15 };

const llmSpan = (change: Partial<Span>) =>
  ({
    id: change.model,
    trace_id: "trace-1",
    type: SPAN_TYPE.llm,
    provider: "acme",
    usage,
    ...change,
  }) as Span;

const trace = { id: "trace-1", name: "trace" } as Trace;

const renderViewer = (data: Trace | Span, spans?: Span[]) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <QueryParamProvider adapter={WindowHistoryAdapter}>
        <PermissionsProvider value={DEFAULT_PERMISSIONS}>
          <TooltipProvider>
            <TraceDataViewer
              data={data}
              projectId="project-1"
              traceId="trace-1"
              setActiveSection={vi.fn()}
              isSpansLazyLoading={false}
              spans={spans}
            />
          </TooltipProvider>
        </PermissionsProvider>
      </QueryParamProvider>
    </QueryClientProvider>,
  );

const chip = () => screen.queryByTestId("no-price-chip");

describe("TraceDataViewer No price chip", () => {
  const priced = llmSpan({ model: "gpt-4o-mini", total_estimated_cost: 0.001 });
  const unknownA = llmSpan({ model: "unknown-a" });
  const unknownB = llmSpan({ model: "unknown-b" });
  const tool = llmSpan({ model: "a-tool", type: SPAN_TYPE.tool });

  it("shows a trace with no cost the trace's unpriced LLM spans", () => {
    renderViewer(trace, [priced, unknownA, tool, unknownB]);

    expect(chip()!.getAttribute("data-scope")).toBe("trace");
    expect(chip()!.textContent).toBe("unknown-a, unknown-b");
  });

  it("shows a span with no cost only its own data, not the trace's other spans", () => {
    renderViewer(unknownA, [unknownA, unknownB]);

    expect(chip()!.getAttribute("data-scope")).toBe("span");
    expect(chip()!.textContent).toBe("unknown-a");
  });

  it("shows no chip on a priced trace, even when some of its spans have no price", () => {
    renderViewer({ ...trace, total_estimated_cost: 0.002 }, [priced, unknownA]);

    expect(chip()).toBeNull();
  });

  it("shows no chip on a priced span", () => {
    renderViewer(priced, [priced, unknownA]);

    expect(chip()).toBeNull();
  });
});
