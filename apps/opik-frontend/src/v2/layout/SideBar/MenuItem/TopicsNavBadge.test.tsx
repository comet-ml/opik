import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { PROJECT_TOPICS_STATUS, ProjectTopics } from "@/types/topics";
import {
  COLLECTING_TOPICS,
  makeProjectTopics,
  makeTopic,
} from "@/v2/pages/TopicsPage/__fixtures__/topics";

const topics = vi.hoisted(() => ({
  data: undefined as ProjectTopics | undefined,
  options: undefined as { enabled?: boolean } | undefined,
}));
const seen = vi.hoisted(() => ({ current: false }));
const project = vi.hoisted(() => ({ id: "project-1" }));
const route = vi.hoisted(() => ({ pathname: "/ws/projects/p/logs" }));
const trackEvent = vi.hoisted(() => vi.fn());

vi.mock("@tanstack/react-router", () => ({
  useRouterState: ({ select }: { select: (s: unknown) => boolean }) =>
    select({ location: { pathname: route.pathname } }),
}));
vi.mock("@/lib/analytics/tracking", () => ({
  OpikEvent: { TOPICS_NAV_BADGE_SHOWN: "nav_badge_shown" },
  trackEvent,
}));

vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => project.id,
}));
vi.mock("@/api/topics/useProjectTopics", () => ({
  default: (_params: unknown, options: { enabled?: boolean }) => {
    topics.options = options;
    return { data: topics.data };
  },
}));
vi.mock("@/hooks/useTopicsSeen", () => ({
  default: () => seen.current,
}));

import TopicsNavBadge from "./TopicsNavBadge";

describe("TopicsNavBadge", () => {
  beforeEach(() => {
    topics.data = makeProjectTopics();
    seen.current = false;
    route.pathname = "/ws/projects/p/logs";
    trackEvent.mockClear();
  });

  it("shows Ready once the first map is built and not yet seen", () => {
    render(<TopicsNavBadge collapsed={false} />);
    expect(screen.getByText("Ready")).toBeInTheDocument();
  });

  it.each([
    ["collecting", COLLECTING_TOPICS],
    ["disabled", makeProjectTopics({ status: PROJECT_TOPICS_STATUS.disabled })],
    [
      "ready with no topic traces in the window",
      makeProjectTopics({ topics: [makeTopic({ count: 0 })] }),
    ],
    ["not loaded", undefined],
  ])("shows nothing while the project is %s", (_, data) => {
    topics.data = data;
    const { container } = render(<TopicsNavBadge collapsed={false} />);
    expect(container).toBeEmptyDOMElement();
  });

  it("shows nothing and reads nothing once the map is seen", () => {
    seen.current = true;
    const { container } = render(<TopicsNavBadge collapsed={false} />);
    expect(container).toBeEmptyDOMElement();
    expect(topics.options?.enabled).toBe(false);
  });

  it("reports the badge once per project, whatever remounts it", () => {
    project.id = "reported-once";
    const { unmount } = render(<TopicsNavBadge collapsed />);
    unmount();
    render(<TopicsNavBadge collapsed={false} />);
    expect(trackEvent.mock.calls).toEqual([
      ["nav_badge_shown", { project_id: "reported-once", collapsed: true }],
    ]);
  });

  it("reports nothing when the map gets ready on the Topics page", () => {
    project.id = "on-topics";
    route.pathname = "/ws/projects/on-topics/topics";
    render(<TopicsNavBadge collapsed={false} />);
    expect(trackEvent).not.toHaveBeenCalled();
  });
});
