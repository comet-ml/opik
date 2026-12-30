import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { AxiosError, AxiosResponse } from "axios";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { THEME_MODE } from "@/constants/theme";
import { TooltipProvider } from "@/ui/tooltip";
import {
  PROJECT_TOPICS_STATUS,
  ProjectTopics,
  TOPICS_ATTEMPT_STATUS,
  TopicStats,
} from "@/types/topics";
import {
  COLLECTING_TOPICS,
  makeFirstBuildTopics,
  makeProjectTopics,
  makeSeries,
  makeTopic,
} from "@/v2/pages/TopicsPage/__fixtures__/topics";
import { TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";

type TopicsQuery = {
  data?: ProjectTopics;
  isPending: boolean;
  isError: boolean;
  error: unknown;
  failureCount?: number;
};

type TogglesQuery = {
  data?: Record<string, boolean>;
  isError: boolean;
};

const query = vi.hoisted(() => ({
  current: {} as TopicsQuery,
  enabled: undefined as boolean | undefined,
}));
const toggles = vi.hoisted(() => ({ current: {} as TogglesQuery }));
const toast = vi.hoisted(() => vi.fn());
const trackEvent = vi.hoisted(() => vi.fn());
const screenSize = vi.hoisted(() => ({ wide: true }));

// The page's content width: past the drawer switch (820 px), or under it.
vi.mock("@/hooks/useObserveResizeNode", async () => {
  const { useEffect } = await import("react");
  return {
    useObserveResizeNode: (
      onChange: (node: { clientWidth: number }) => void,
    ) => {
      useEffect(
        () => onChange({ clientWidth: screenSize.wide ? 1200 : 700 }),
        [onChange],
      );
      return { ref: () => {} };
    },
  };
});

vi.mock("@/api/topics/useProjectTopics", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  default: (_params: unknown, options?: { enabled?: boolean }) => {
    query.enabled = options?.enabled;
    return { failureCount: 0, ...query.current };
  },
}));

vi.mock("@/api/feature-toggle/useFeatureToggle", () => ({
  default: () => toggles.current,
}));

vi.mock("@/ui/use-toast", () => ({
  useToast: () => ({ toast }),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "p1",
  useActiveWorkspaceName: () => "ws",
}));

vi.mock("@tanstack/react-router", () => ({
  Navigate: ({ to }: { to: string }) => (
    <div data-testid="navigate" data-to={to} />
  ),
  Link: ({ children }: { children: React.ReactNode }) => <a>{children}</a>,
  useParams: () => ({ projectId: "p1" }),
}));

vi.mock("@/contexts/theme-provider", () => ({
  useTheme: () => ({ themeMode: THEME_MODE.LIGHT }),
}));

vi.mock("@/lib/analytics/tracking", () => ({
  OpikEvent: {
    TOPICS_PAGE_VIEWED: "page_viewed",
    TOPICS_TOPIC_OPENED: "topic_opened",
  },
  trackEvent,
}));

vi.mock("@/v2/layout/PageBodyScrollContainer/PageBodyScrollContainer", () => ({
  default: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));

vi.mock("@/v2/pages/TopicsPage/TopicsPageSkeleton", () => ({
  default: () => <div data-testid="skeleton" />,
}));

// The map's order and selection as text, and a button per topic and per sort for clicks.
vi.mock("@/v2/pages/TopicsPage/TopicsMap/TopicsMap", () => ({
  default: ({
    topics,
    selectedId,
    onSelect,
    onSortChange,
    height,
  }: {
    topics: TopicStats[];
    selectedId: string;
    onSelect: (id: string) => void;
    onSortChange: (sort: TOPICS_SORT) => void;
    height: number;
  }) => (
    <div>
      <div data-testid="map" data-selected={selectedId} data-height={height}>
        {topics.map((topic) => topic.id).join(",")}
      </div>
      {topics.map((topic) => (
        <button key={topic.id} onClick={() => onSelect(topic.id)}>
          select {topic.id}
        </button>
      ))}
      <button onClick={() => onSortChange(TOPICS_SORT.growth)}>
        sort by growth
      </button>
    </div>
  ),
}));

vi.mock("@/v2/pages/TopicsPage/TopicPanel/TopicPanel", () => ({
  default: ({
    topic,
    inDrawer,
    isDefault,
  }: {
    topic: TopicStats;
    inDrawer: boolean;
    isDefault: boolean;
  }) => (
    <div data-testid="panel" data-in-drawer={inDrawer} data-default={isDefault}>
      {topic.id}
    </div>
  ),
}));

import TopicsPage from "./TopicsPage";

const loaded = (data: ProjectTopics): TopicsQuery => ({
  data,
  isPending: false,
  isError: false,
  error: null,
});

const failed = (status: number): TopicsQuery => {
  const error = new AxiosError("request failed");
  error.response = { status, headers: {} } as AxiosResponse;
  return { data: undefined, isPending: false, isError: true, error };
};

const renderPage = (search = "") => {
  window.history.replaceState(null, "", `/ws/projects/p1/topics${search}`);
  return render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <TopicsPage />
    </QueryParamProvider>,
    { wrapper: TooltipProvider },
  );
};

const twoTopics = () =>
  makeProjectTopics({
    topics: [
      makeTopic({ id: "old", rank: 1, born: "2026-10-01" }),
      makeTopic({ id: "newest", rank: 2, born: "2026-11-04" }),
    ],
  });

const searchParam = (name: string) =>
  new URLSearchParams(window.location.search).get(name);

describe("TopicsPage", () => {
  beforeEach(() => {
    query.current = loaded(makeProjectTopics());
    toggles.current = { data: { topics_enabled: true }, isError: false };
    toast.mockClear();
    trackEvent.mockClear();
    screenSize.wide = true;
    localStorage.clear();
  });

  it("clears the sidebar's Ready badge once a ready project opens", () => {
    renderPage();
    expect(localStorage.getItem("topics-seen:p1")).not.toBeNull();
  });

  it("reports the page once per state as a first map view, not again on a refetch", () => {
    query.current = loaded(twoTopics());
    const { rerender } = renderPage();
    query.current = loaded(twoTopics());
    rerender(
      <QueryParamProvider adapter={WindowHistoryAdapter}>
        <TopicsPage />
      </QueryParamProvider>,
    );
    const views = trackEvent.mock.calls.filter(([e]) => e === "page_viewed");
    expect(views).toEqual([
      [
        "page_viewed",
        expect.objectContaining({
          project_id: "p1",
          state: "ready",
          is_first_map_view: true,
          topics_count: 2,
        }),
      ],
    ]);
  });

  it("reports a clicked topic, not the one selected by default", () => {
    query.current = loaded(twoTopics());
    renderPage();
    expect(trackEvent).not.toHaveBeenCalledWith(
      "topic_opened",
      expect.anything(),
    );
    fireEvent.click(screen.getByText("select newest"));
    expect(trackEvent).toHaveBeenCalledWith(
      "topic_opened",
      expect.objectContaining({
        project_id: "p1",
        topic_id: "newest",
        rank: 2,
        source: "map",
      }),
    );
  });

  it("reports no open for a click on the topic already open", () => {
    query.current = loaded(twoTopics());
    renderPage("?topic=newest");
    fireEvent.click(screen.getByText("select newest"));
    expect(trackEvent).not.toHaveBeenCalledWith(
      "topic_opened",
      expect.anything(),
    );
  });

  it("reports each step of the first build the user sees", () => {
    query.current = loaded(makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.running));
    const { rerender } = renderPage();
    query.current = loaded(makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.failed));
    rerender(
      <QueryParamProvider adapter={WindowHistoryAdapter}>
        <TopicsPage />
      </QueryParamProvider>,
    );
    const steps = trackEvent.mock.calls
      .filter(([e]) => e === "page_viewed")
      .map(([, properties]) => properties.first_build);
    expect(steps).toEqual(["building", "failed"]);
  });

  it.each([
    ["", "true"],
    ["?topic=old", "false"],
  ])("tells the panel whether its topic is the default one: %s", (url, is) => {
    query.current = loaded(twoTopics());
    renderPage(url);
    expect(screen.getByTestId("panel").dataset.default).toBe(is);
  });

  it("keeps the Ready badge while the project collects traces", () => {
    query.current = loaded(COLLECTING_TOPICS);
    renderPage();
    expect(localStorage.getItem("topics-seen:p1")).toBeNull();
  });

  it("waits for the toggles before it reads the topics", () => {
    toggles.current = { data: undefined, isError: false };
    query.current = {
      data: undefined,
      isPending: true,
      isError: false,
      error: null,
    };
    renderPage();
    expect(query.enabled).toBe(false);
    expect(screen.getByTestId("skeleton")).toBeInTheDocument();
  });

  it("redirects to the project home when the loaded toggle is off, without reading the topics", () => {
    toggles.current = { data: { topics_enabled: false }, isError: false };
    renderPage();
    expect(query.enabled).toBe(false);
    expect(screen.getByTestId("navigate")).toHaveAttribute(
      "data-to",
      "/$workspaceName/projects/$projectId/home",
    );
  });

  it("lets the read API decide when the toggles fail to load", () => {
    toggles.current = { data: undefined, isError: true };
    renderPage();
    expect(query.enabled).toBe(true);
    expect(screen.getByTestId("map")).toBeInTheDocument();
  });

  it("says it retries while the backend asks to wait", () => {
    query.current = {
      data: undefined,
      isPending: true,
      isError: false,
      error: null,
      failureCount: 1,
    };
    renderPage();
    expect(screen.getByRole("status")).toHaveTextContent(
      "Topics are busy. Retrying…",
    );
    expect(screen.getByTestId("skeleton")).toBeInTheDocument();
  });

  it("shows the skeleton while the topics load", () => {
    query.current = {
      data: undefined,
      isPending: true,
      isError: false,
      error: null,
    };
    renderPage();
    expect(screen.getByTestId("skeleton")).toBeInTheDocument();
  });

  it("redirects to the project home when the workspace is not opted in", () => {
    query.current = loaded(
      makeProjectTopics({ status: PROJECT_TOPICS_STATUS.disabled }),
    );
    renderPage();
    expect(screen.getByTestId("navigate")).toBeInTheDocument();
  });

  it("says the project is too large for a too_large read, with no retry hint", () => {
    query.current = loaded(
      makeProjectTopics({ status: PROJECT_TOPICS_STATUS.too_large }),
    );
    renderPage();
    expect(
      screen.getByText("This project is too large for topics"),
    ).toBeInTheDocument();
    expect(screen.queryByText(/try again later/)).not.toBeInTheDocument();
    expect(screen.queryByTestId("map")).not.toBeInTheDocument();
    expect(toast).not.toHaveBeenCalled();
  });

  it.each([400, 500, 422])("shows an error for a %i", (status) => {
    query.current = failed(status);
    renderPage();
    expect(screen.getByText("Something went wrong")).toBeInTheDocument();
    expect(screen.queryByTestId("navigate")).not.toBeInTheDocument();
  });

  it("says the project is not found for a 404", () => {
    query.current = failed(404);
    renderPage();
    expect(screen.getByText("Project not found")).toBeInTheDocument();
    expect(screen.queryByText(/try again later/)).not.toBeInTheDocument();
  });

  it("keeps the topics shown when a refetch fails", () => {
    query.current = { ...failed(503), data: twoTopics() };
    renderPage();
    expect(screen.getByTestId("map")).toHaveTextContent("old,newest");
    expect(screen.queryByText("Something went wrong")).not.toBeInTheDocument();
    expect(toast).toHaveBeenCalledTimes(1);
  });

  it("shows the progress while the project collects traces", () => {
    query.current = loaded(COLLECTING_TOPICS);
    renderPage();
    expect(screen.getByRole("progressbar")).toHaveAttribute(
      "aria-valuenow",
      "35",
    );
  });

  it("keeps the progress, not the build steps, while the first build waits to start", () => {
    query.current = loaded(makeFirstBuildTopics());
    renderPage();
    expect(screen.getByRole("progressbar")).toHaveAttribute(
      "aria-valuenow",
      "100",
    );
    expect(
      screen.queryByRole("heading", { name: "Building your first topics" }),
    ).not.toBeInTheDocument();
    expect(screen.getByText(/once the first build runs/)).toBeInTheDocument();
  });

  it.each([
    [
      "a running first build",
      makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.running),
      "Building your first topics",
    ],
    [
      "a failed build",
      makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.failed),
      "Topics are not ready yet",
    ],
    [
      "a run that saved no topics",
      { ...COLLECTING_TOPICS, last_run_at: "2026-11-04T02:00:00Z" },
      "No recurring topics yet",
    ],
  ])("stands in for the map after %s", (_, data, heading) => {
    query.current = loaded(data);
    renderPage();
    expect(screen.getByRole("heading", { name: heading })).toBeInTheDocument();
    expect(screen.queryByTestId("map")).not.toBeInTheDocument();
    expect(screen.queryByTestId("panel")).not.toBeInTheDocument();
  });

  it("shows the map of a ready project under 100 traces", () => {
    query.current = loaded(makeProjectTopics({ total_traces: 70 }));
    renderPage();
    expect(screen.getByTestId("map")).toBeInTheDocument();
    expect(screen.queryByRole("progressbar")).not.toBeInTheDocument();
  });

  it("says in one line that no topic has traces in the window", () => {
    query.current = loaded(
      makeProjectTopics({
        topics: [makeTopic({ count: 0, share: 0 })],
      }),
    );
    renderPage();
    expect(screen.queryByTestId("map")).not.toBeInTheDocument();
    expect(
      screen.getByText(
        "No topic had traces in the last 30 days. The map shows again as new traces arrive.",
      ),
    ).toBeInTheDocument();
  });

  it("maps the topics with traces and selects the first by rank", () => {
    query.current = loaded(
      makeProjectTopics({
        topics: [
          makeTopic({ id: "t2", rank: 2 }),
          makeTopic({ id: "t1", rank: 1 }),
          makeTopic({ id: "quiet", rank: 3, count: 0, share: 0 }),
        ],
      }),
    );
    renderPage();
    expect(screen.getByTestId("map")).toHaveTextContent("t1,t2");
    expect(screen.getByTestId("map")).toHaveAttribute("data-selected", "t1");
    expect(screen.getByTestId("panel")).toHaveTextContent("t1");
    expect(screen.getByTestId("panel")).toHaveAttribute(
      "data-in-drawer",
      "false",
    );
    expect(searchParam("topic")).toBeNull();
  });

  // Not the first by rank, so the fallback can't pick it.
  it("selects the topic in the URL", () => {
    query.current = loaded(twoTopics());
    renderPage("?topic=newest");
    expect(screen.getByTestId("map")).toHaveAttribute(
      "data-selected",
      "newest",
    );
    expect(screen.getByTestId("panel")).toHaveTextContent("newest");
  });

  it("sorts by the URL's order", () => {
    // Earlier 7 days, then the last 7 days, then today.
    const series = (before: number, last: number) =>
      makeSeries([...Array(7).fill(before), ...Array(7).fill(last), 0]);
    query.current = loaded(
      makeProjectTopics({
        topics: [
          makeTopic({ id: "steady", rank: 1, series: series(10, 10) }),
          makeTopic({ id: "growing", rank: 2, series: series(10, 30) }),
        ],
      }),
    );
    renderPage("?sort=growth");
    expect(screen.getByTestId("map")).toHaveTextContent("growing,steady");
  });

  it("opens a link with the removed first-seen sort in the default order", () => {
    query.current = loaded(twoTopics());
    renderPage("?sort=first_seen");
    expect(screen.getByTestId("map")).toHaveTextContent("old,newest");
  });

  // The window adapter doesn't re-render on a URL change; the test above covers the URL's topic in the panel.
  it("puts the clicked topic and sort in the URL", () => {
    query.current = loaded(twoTopics());
    renderPage();
    fireEvent.click(screen.getByText("select newest"));
    expect(searchParam("topic")).toBe("newest");
    fireEvent.click(screen.getByText("sort by growth"));
    expect(searchParam("sort")).toBe(TOPICS_SORT.growth);
  });

  describe("on a narrow screen", () => {
    beforeEach(() => {
      screenSize.wide = false;
    });

    it("selects no topic by default and shows no panel", () => {
      query.current = loaded(twoTopics());
      renderPage();
      expect(screen.getByTestId("map")).not.toHaveAttribute("data-selected");
      expect(screen.queryByTestId("panel")).not.toBeInTheDocument();
      expect(screen.queryByText("Topic details")).not.toBeInTheDocument();
    });

    it("opens the URL's topic in a sheet", () => {
      query.current = loaded(twoTopics());
      renderPage("?topic=newest");
      expect(screen.getByRole("dialog")).toHaveTextContent("Topic details");
      expect(screen.getByTestId("panel")).toHaveTextContent("newest");
      expect(screen.getByTestId("panel")).toHaveAttribute(
        "data-in-drawer",
        "true",
      );
      expect(screen.getByTestId("map")).toHaveAttribute(
        "data-selected",
        "newest",
      );
    });

    it("moves to the next topic, and closes the sheet with Esc", () => {
      query.current = loaded(twoTopics());
      renderPage("?topic=old");
      fireEvent.click(screen.getByRole("button", { name: /Next/ }));
      expect(searchParam("topic")).toBe("newest");
      fireEvent.keyDown(screen.getByRole("dialog"), { key: "Escape" });
      expect(searchParam("topic")).toBeNull();
    });
  });
});
