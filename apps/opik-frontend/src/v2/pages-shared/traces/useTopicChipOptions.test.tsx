import React from "react";
import { act, renderHook, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import api from "@/api/api";
import { Filter } from "@/types/filters";
import { SingleSelectChipDefinition } from "@/shared/filter-chips/types";
import useTopicChipOptions from "./useTopicChipOptions";

const isTopicsEnabled = vi.hoisted(() => ({ value: true }));
// The toggles query: undefined while it loads.
const toggles = vi.hoisted(() => ({
  data: undefined as Record<string, boolean> | undefined,
}));

vi.mock("@/api/api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/api/api")>()),
  default: { get: vi.fn() },
}));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => isTopicsEnabled.value,
}));

vi.mock("@/api/feature-toggle/useFeatureToggle", () => ({
  default: () => ({ data: toggles.data }),
}));

const URL_KEY = "traces_filters";
const MEMORY_KEY = "logs-filters:p1:traces_filters";

const TOPIC_FILTER = {
  id: "f1",
  field: "topic_id",
  type: "string",
  operator: "=",
  value: "t1",
} as Filter;

const setUrlFilters = (filters: unknown[]) =>
  window.history.replaceState(
    null,
    "",
    `/?${URL_KEY}=${encodeURIComponent(JSON.stringify(filters))}`,
  );

const render = () => {
  const queryClient = new QueryClient();
  const wrapper = ({ children }: { children: React.ReactNode }) => (
    <QueryClientProvider client={queryClient}>
      <QueryParamProvider adapter={WindowHistoryAdapter}>
        {children}
      </QueryParamProvider>
    </QueryClientProvider>
  );
  return renderHook(
    () =>
      useTopicChipOptions({
        projectId: "p1",
        isTracesTab: true,
        filtersUrlKey: URL_KEY,
        filtersMemoryKey: MEMORY_KEY,
      }),
    { wrapper },
  );
};

const chip = (result: { current: ReturnType<typeof useTopicChipOptions> }) =>
  result.current.topicChip as SingleSelectChipDefinition | undefined;

describe("useTopicChipOptions", () => {
  beforeEach(() => {
    vi.mocked(api.get).mockReset();
    vi.mocked(api.get).mockResolvedValue({
      data: { status: "collecting", topics: [] },
    });
    isTopicsEnabled.value = true;
    toggles.data = { topics_enabled: true };
    window.history.replaceState(null, "", "/");
    localStorage.clear();
  });

  it("does not read the topics on a plain Logs visit", () => {
    render();
    expect(api.get).not.toHaveBeenCalled();
  });

  it("reads the topics when the URL holds a topic filter", async () => {
    setUrlFilters([TOPIC_FILTER]);
    render();
    await waitFor(() => expect(api.get).toHaveBeenCalledTimes(1));
  });

  it("reads the topics once the topic chip opens, not another chip, and says when there are none", async () => {
    const { result } = render();
    act(() => result.current.onChipOpen("tags"));
    expect(api.get).not.toHaveBeenCalled();

    act(() => result.current.onChipOpen("topic_id"));
    await waitFor(() =>
      expect(chip(result)?.emptyMessage).toBe("No topics yet"),
    );
    expect(api.get).toHaveBeenCalledTimes(1);
  });

  it("keeps a remembered topic filter's chip when the URL has no filters", async () => {
    localStorage.setItem(MEMORY_KEY, JSON.stringify([TOPIC_FILTER]));
    const { result } = render();
    expect(chip(result)?.options).toEqual([{ label: "t1", value: "t1" }]);
    await waitFor(() => expect(api.get).toHaveBeenCalledTimes(1));
  });

  it("has no chip while Topics are off and no topic filter is set", () => {
    isTopicsEnabled.value = false;
    expect(render().result.current.topicChip).toBeUndefined();
  });

  it("keeps a topic filter's id while the toggles load", () => {
    isTopicsEnabled.value = false;
    toggles.data = undefined;
    setUrlFilters([TOPIC_FILTER]);
    const { result } = render();
    expect(chip(result)?.options).toEqual([{ label: "t1", value: "t1" }]);
  });

  it("labels a topic filter as removed while Topics are off, without reading", () => {
    isTopicsEnabled.value = false;
    toggles.data = { topics_enabled: false };
    setUrlFilters([TOPIC_FILTER]);
    const { result } = render();
    expect(chip(result)?.options).toEqual([
      { label: "Removed topic", value: "t1" },
    ]);
    expect(api.get).not.toHaveBeenCalled();
  });

  it("skips a null entry in the URL filters", () => {
    setUrlFilters([null, TOPIC_FILTER]);
    const { result } = render();
    expect(chip(result)?.options).toEqual([{ label: "t1", value: "t1" }]);
  });

  it("labels a topic the ready list lacks as removed", async () => {
    vi.mocked(api.get).mockResolvedValue({
      data: {
        status: "ready",
        topics: [{ id: "t2", name: "Garden layouts", rank: 1 }],
      },
    });
    setUrlFilters([TOPIC_FILTER]);
    const { result } = render();
    await waitFor(() =>
      expect(chip(result)?.options).toContainEqual({
        label: "Removed topic",
        value: "t1",
      }),
    );
  });

  it("reads again when the chip opens after a failed read", async () => {
    vi.mocked(api.get).mockRejectedValueOnce(new Error("busy"));
    const { result } = render();
    act(() => result.current.onChipOpen("topic_id"));
    await waitFor(() =>
      expect(chip(result)?.emptyMessage).toBe("Couldn't load topics"),
    );

    act(() => result.current.onChipOpen("topic_id"));
    await waitFor(() =>
      expect(chip(result)?.emptyMessage).toBe("No topics yet"),
    );
    expect(api.get).toHaveBeenCalledTimes(2);
  });
});
