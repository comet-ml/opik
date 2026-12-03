import { createElement, ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { AxiosError, AxiosResponse } from "axios";
import api from "@/api/api";
import { PROJECT_TOPICS_STATUS } from "@/types/topics";
import useProjectTopics, {
  getProjectTopicsRetryDelay,
  shouldRetryProjectTopics,
} from "./useProjectTopics";

vi.mock("@/api/api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/api/api")>()),
  default: { get: vi.fn() },
}));

const httpError = (status: number, headers: Record<string, string> = {}) => {
  const error = new AxiosError("request failed");
  error.response = { status, headers } as AxiosResponse;
  return error;
};

describe("shouldRetryProjectTopics", () => {
  it.each([501, 404, 500, 400])("does not retry a %i", (status) => {
    expect(shouldRetryProjectTopics(0, httpError(status))).toBe(false);
  });

  it("retries a 503 up to 3 times", () => {
    expect(shouldRetryProjectTopics(0, httpError(503))).toBe(true);
    expect(shouldRetryProjectTopics(2, httpError(503))).toBe(true);
    expect(shouldRetryProjectTopics(3, httpError(503))).toBe(false);
  });
});

describe("getProjectTopicsRetryDelay", () => {
  it("waits Retry-After seconds on a 503, at most 30", () => {
    expect(
      getProjectTopicsRetryDelay(1, httpError(503, { "retry-after": "2" })),
    ).toBe(2000);
    expect(
      getProjectTopicsRetryDelay(1, httpError(503, { "retry-after": "3600" })),
    ).toBe(30_000);
  });

  it("waits 5 seconds when Retry-After is missing or not a number", () => {
    expect(getProjectTopicsRetryDelay(1, httpError(503))).toBe(5000);
    expect(
      getProjectTopicsRetryDelay(1, httpError(503, { "retry-after": "abc" })),
    ).toBe(5000);
  });
});

describe("useProjectTopics", () => {
  it("returns a 200 with status too_large as data, read once", async () => {
    vi.mocked(api.get).mockResolvedValue({
      data: { status: PROJECT_TOPICS_STATUS.too_large, topics: [] },
    });
    const queryClient = new QueryClient();
    const wrapper = ({ children }: { children: ReactNode }) =>
      createElement(QueryClientProvider, { client: queryClient }, children);
    const { result } = renderHook(
      () => useProjectTopics({ projectId: "project-1" }),
      { wrapper },
    );

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(result.current.data?.status).toBe(PROJECT_TOPICS_STATUS.too_large);
    expect(api.get).toHaveBeenCalledTimes(1);
  });
});
