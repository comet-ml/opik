import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { TooltipProvider } from "@/ui/tooltip";
import { SPANS_REST_ENDPOINT, TRACES_REST_ENDPOINT } from "@/api/api";
import CostBreakdownHoverCard from "./CostBreakdownHoverCard";

const { get, post, isEnabled } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  isEnabled: vi.fn(),
}));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { get, post } };
});

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => isEnabled(),
}));

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => <a>{children}</a>,
}));

const THREAD_TRACES = [{ id: "trace-1" }, { id: "trace-2" }];

const page = (content: object[]) => ({
  data: { content, total: content.length, sortable_by: [] },
});

const respond = async (url: string) =>
  url === TRACES_REST_ENDPOINT ? page(THREAD_TRACES) : page([]);

const renderThreadCost = () =>
  render(
    <QueryClientProvider
      client={
        new QueryClient({ defaultOptions: { queries: { retry: false } } })
      }
    >
      <TooltipProvider>
        <CostBreakdownHoverCard
          target={{
            kind: "thread",
            projectId: "project-1",
            threadId: "thread-1",
            cost: 0.42,
          }}
          tooltip="Estimated cost $0.42"
        >
          <span data-testid="cost-chip">$0.42</span>
        </CostBreakdownHoverCard>
      </TooltipProvider>
    </QueryClientProvider>,
  );

const costChip = () => screen.getByTestId("cost-chip");

const hoverCost = () =>
  fireEvent.pointerEnter(costChip(), { pointerType: "mouse" });

const requestedUrls = () => get.mock.calls.map(([url]) => url);

describe("thread cost card requests", () => {
  beforeEach(() => {
    get.mockReset();
    post.mockReset();
    isEnabled.mockReset();
  });

  it("sends no request when model prices are off", async () => {
    isEnabled.mockReturnValue(false);
    renderThreadCost();

    hoverCost();
    await new Promise((resolve) => setTimeout(resolve, 600));

    expect(get).not.toHaveBeenCalled();
    expect(post).not.toHaveBeenCalled();
  });

  it("loads the thread's traces and their spans only once the card opens", async () => {
    isEnabled.mockReturnValue(true);
    get.mockImplementation(respond);
    renderThreadCost();

    expect(get).not.toHaveBeenCalled();

    hoverCost();

    await waitFor(() =>
      expect(requestedUrls()).toEqual([
        TRACES_REST_ENDPOINT,
        SPANS_REST_ENDPOINT,
        SPANS_REST_ENDPOINT,
      ]),
    );
    expect(
      get.mock.calls.slice(1).map(([, config]) => config.params.trace_id),
    ).toEqual(["trace-1", "trace-2"]);
    expect(post).not.toHaveBeenCalled();
  });

  it("cancels a request still running when the card closes", async () => {
    isEnabled.mockReturnValue(true);
    get.mockImplementation(() => new Promise(() => {}));
    renderThreadCost();

    hoverCost();
    await waitFor(() => expect(get).toHaveBeenCalledTimes(1));
    const { signal } = get.mock.calls[0][1];

    fireEvent.pointerLeave(costChip(), { pointerType: "mouse" });

    await waitFor(() => expect(signal.aborted).toBe(true));
  });
});
