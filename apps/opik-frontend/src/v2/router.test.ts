import { beforeEach, describe, expect, it, vi } from "vitest";
import posthog from "posthog-js";
import { router } from "@/v2/router";

vi.mock("posthog-js", () => ({
  default: { __loaded: true, capture: vi.fn() },
}));

const goTo = async (path: string) => {
  router.history.push(path, {});
  await new Promise((resolve) => setTimeout(resolve));
};

describe("page views", () => {
  beforeEach(async () => {
    await goTo("/ws/projects");
    posthog.__loaded = true;
    vi.mocked(posthog.capture).mockClear();
  });

  it("reports a page change once the address shows the new page", async () => {
    let reportedFrom = "";
    vi.mocked(posthog.capture).mockImplementationOnce(() => {
      reportedFrom = window.location.pathname;
      return undefined;
    });
    await goTo("/ws/dashboards");
    expect(posthog.capture).toHaveBeenCalledExactlyOnceWith("$pageview");
    expect(reportedFrom).toBe("/ws/dashboards");
  });

  it("ignores a change of query parameters only", async () => {
    await goTo("/ws/projects?page=2");
    expect(posthog.capture).not.toHaveBeenCalled();
  });

  it("stays quiet when PostHog is not in use", async () => {
    posthog.__loaded = false;
    await goTo("/ws/dashboards");
    expect(posthog.capture).not.toHaveBeenCalled();
  });
});
