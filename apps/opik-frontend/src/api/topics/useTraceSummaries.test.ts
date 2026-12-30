import { createElement, ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api from "@/api/api";
import useTraceSummaries from "./useTraceSummaries";

vi.mock("@/api/api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/api/api")>()),
  default: { get: vi.fn() },
}));

const renderSummaries = (traceIds: string[]) => {
  const queryClient = new QueryClient();
  const wrapper = ({ children }: { children: ReactNode }) =>
    createElement(QueryClientProvider, { client: queryClient }, children);
  return renderHook(() => useTraceSummaries({ projectId: "p1", traceIds }), {
    wrapper,
  });
};

describe("useTraceSummaries", () => {
  beforeEach(() => {
    vi.mocked(api.get).mockReset();
  });

  it("reads the summaries of the given traces", async () => {
    const summaries = [{ trace_id: "t1", summary: "User plans a garden" }];
    vi.mocked(api.get).mockResolvedValue({ data: { summaries } });
    const { result } = renderSummaries(["t1", "t2"]);

    await waitFor(() => expect(result.current.data).toEqual(summaries));
    expect(api.get).toHaveBeenCalledExactlyOnceWith(
      "/v1/private/topics/trace-summaries",
      expect.objectContaining({
        params: { project_id: "p1", trace_ids: '["t1","t2"]' },
      }),
    );
  });

  it("reads nothing and does not load with no traces", () => {
    const { result } = renderSummaries([]);

    expect(result.current.isLoading).toBe(false);
    expect(api.get).not.toHaveBeenCalled();
  });
});
