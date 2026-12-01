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

vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "project-1",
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
  });

  it("shows Ready once the first map is built and not yet seen", () => {
    render(<TopicsNavBadge collapsed={false} />);
    expect(screen.getByText("Ready")).toBeInTheDocument();
  });

  it.each([
    ["collecting", COLLECTING_TOPICS],
    ["disabled", makeProjectTopics({ status: PROJECT_TOPICS_STATUS.disabled })],
    [
      "under 100 traces, where the page shows its empty state",
      makeProjectTopics({ total_traces: 70 }),
    ],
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
});
