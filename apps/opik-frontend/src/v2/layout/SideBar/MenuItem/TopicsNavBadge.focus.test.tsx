import React from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act, render, screen, waitFor } from "@testing-library/react";
import {
  focusManager,
  QueryClient,
  QueryClientProvider,
} from "@tanstack/react-query";
import api from "@/api/api";
import { makeProjectTopics } from "@/v2/pages/TopicsPage/__fixtures__/topics";

const seen = vi.hoisted(() => ({ current: false }));

vi.mock("@/api/api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/api/api")>()),
  default: { get: vi.fn() },
}));
vi.mock("@tanstack/react-router", () => ({
  useRouterState: () => false,
}));
vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "project-1",
}));
vi.mock("@/hooks/useTopicsSeen", () => ({
  default: () => seen.current,
}));

import TopicsNavBadge from "./TopicsNavBadge";

const get = vi.mocked(api.get);

// Back to the tab after the read went stale (5 min).
const returnToTabLater = () =>
  act(() => {
    focusManager.setFocused(false);
    vi.setSystemTime(Date.now() + 6 * 60 * 1000);
    focusManager.setFocused(true);
  });

const renderBadge = (client: QueryClient) =>
  render(
    <QueryClientProvider client={client}>
      <TopicsNavBadge collapsed={false} />
    </QueryClientProvider>,
  );

describe("TopicsNavBadge on window focus", () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"] });
    seen.current = false;
    get.mockReset();
    get.mockResolvedValue({ data: makeProjectTopics() });
  });

  afterEach(() => {
    focusManager.setFocused(undefined);
    vi.useRealTimers();
  });

  it("reads again when the user comes back while the map is unseen", async () => {
    renderBadge(new QueryClient());
    expect(await screen.findByText("Ready")).toBeInTheDocument();
    expect(get).toHaveBeenCalledTimes(1);

    returnToTabLater();
    await waitFor(() => expect(get).toHaveBeenCalledTimes(2));
  });

  it("reuses a fresh read when the user comes back within 5 minutes", async () => {
    renderBadge(new QueryClient());
    expect(await screen.findByText("Ready")).toBeInTheDocument();

    act(() => {
      focusManager.setFocused(false);
      vi.setSystemTime(Date.now() + 60 * 1000);
      focusManager.setFocused(true);
    });
    await act(() => Promise.resolve());
    expect(get).toHaveBeenCalledTimes(1);
  });

  it("never reads once the map is seen", async () => {
    seen.current = true;
    renderBadge(new QueryClient());

    returnToTabLater();
    await act(() => Promise.resolve());
    expect(get).not.toHaveBeenCalled();
  });
});
