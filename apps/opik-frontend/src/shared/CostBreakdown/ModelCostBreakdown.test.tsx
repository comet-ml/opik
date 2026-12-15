import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { SPANS_REST_ENDPOINT, TRACES_REST_ENDPOINT } from "@/api/api";
import { groupSpanCosts, priceBilledGroup } from "@/lib/model-prices";
import { readSpanUsage } from "@/lib/model-prices/spanUsage";
import { TooltipProvider } from "@/ui/tooltip";
import ThreadCostBreakdown from "./ThreadCostBreakdown";

const { get, post } = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn() }));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { get, post } };
});

vi.mock("@/lib/model-prices/spanUsage", async (importOriginal) => {
  const actual =
    await importOriginal<typeof import("@/lib/model-prices/spanUsage")>();
  return { ...actual, readSpanUsage: vi.fn(actual.readSpanUsage) };
});

vi.mock("@/lib/model-prices", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/model-prices")>();
  return {
    ...actual,
    groupSpanCosts: vi.fn(actual.groupSpanCosts),
    priceBilledGroup: vi.fn(actual.priceBilledGroup),
  };
});

vi.mock("@/api/model-prices/useBuiltInPrices", () => ({
  default: () => ({ data: [{ model: "gpt-4.1-mini", provider: "openai" }] }),
}));

const TRACE_IDS = ["trace-1", "trace-2", "trace-3"];

const RESOLUTION = {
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
  ],
};

const spanOf = (traceId: string) => ({
  id: `span-of-${traceId}`,
  trace_id: traceId,
  model: "gpt-4.1-mini",
  provider: "openai",
  usage: { prompt_tokens: 90, completion_tokens: 1, total_tokens: 91 },
  total_estimated_cost: 0.0000114,
  total_estimated_cost_version: "1.1;o6",
});

const page = (content: object[]) => ({
  data: { content, total: content.length, sortable_by: [] },
});

const deferred = () => {
  let resolve: (value: unknown) => void = () => {};
  const promise = new Promise((done) => {
    resolve = done;
  });
  return { promise, resolve };
};

const renderThreadCard = () => {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const card = () => (
    <QueryClientProvider client={client}>
      <TooltipProvider>
        <ThreadCostBreakdown
          projectId="project-1"
          threadId="thread-1"
          cost={0.0000342}
        />
      </TooltipProvider>
    </QueryClientProvider>
  );
  const view = render(card());
  return { rerender: () => view.rerender(card()) };
};

describe("ModelCostBreakdown work on a thread", () => {
  beforeEach(() => {
    get.mockReset();
    post.mockReset();
    vi.mocked(groupSpanCosts).mockClear();
    vi.mocked(priceBilledGroup).mockClear();
    vi.mocked(readSpanUsage).mockClear();
  });

  it("groups the spans once, after the last trace's spans arrive", async () => {
    const spanRequests = Object.fromEntries(
      TRACE_IDS.map((traceId) => [traceId, deferred()]),
    );
    get.mockImplementation(async (url, config) =>
      url === TRACES_REST_ENDPOINT
        ? page(TRACE_IDS.map((id) => ({ id })))
        : spanRequests[config.params.trace_id].promise,
    );
    renderThreadCard();

    await waitFor(() =>
      expect(get.mock.calls.map(([url]) => url)).toEqual([
        TRACES_REST_ENDPOINT,
        SPANS_REST_ENDPOINT,
        SPANS_REST_ENDPOINT,
        SPANS_REST_ENDPOINT,
      ]),
    );
    // Each trace's spans land in a render of their own, as they do when the requests finish one by one.
    for (const traceId of TRACE_IDS) {
      await act(async () => {
        spanRequests[traceId].resolve(page([spanOf(traceId)]));
        await new Promise((done) => setTimeout(done, 10));
      });
    }

    expect(
      await screen.findByText("3 spans with a cost · 1 model"),
    ).toBeTruthy();
    expect(groupSpanCosts).toHaveBeenCalledTimes(1);
    expect(readSpanUsage).toHaveBeenCalledTimes(TRACE_IDS.length);
  });

  it("prices an open model row without reading its spans' usage again", async () => {
    get.mockImplementation(async (url, config) =>
      url === TRACES_REST_ENDPOINT
        ? page(TRACE_IDS.map((id) => ({ id })))
        : page([spanOf(config.params.trace_id)]),
    );
    post.mockResolvedValue({ data: RESOLUTION });
    const { rerender } = renderThreadCard();

    fireEvent.click(await screen.findByText("gpt-4.1-mini"));
    expect(
      await screen.findByText(
        "Prices used when these spans ran. Still current.",
      ),
    ).toBeTruthy();
    rerender();
    rerender();

    expect(readSpanUsage).toHaveBeenCalledTimes(TRACE_IDS.length);
    expect(priceBilledGroup).toHaveBeenCalledTimes(1);
  });
});
