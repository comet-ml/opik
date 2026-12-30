import { beforeEach, describe, expect, it, vi } from "vitest";
import * as Sentry from "@sentry/react";
import posthog from "posthog-js";
import { router } from "@/v2/router";

vi.mock("posthog-js", () => ({
  default: { __loaded: true, capture: vi.fn() },
}));

vi.mock("@sentry/react", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@sentry/react")>()),
  addBreadcrumb: vi.fn(),
}));

const goTo = async (path: string) => {
  router.history.push(path, {});
  await new Promise((resolve) => setTimeout(resolve));
};

describe("page changes", () => {
  beforeEach(async () => {
    await goTo("/ws/projects");
    posthog.__loaded = true;
    vi.mocked(posthog.capture).mockClear();
    vi.mocked(Sentry.addBreadcrumb).mockClear();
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
    expect(Sentry.addBreadcrumb).toHaveBeenCalledExactlyOnceWith({
      category: "navigation",
      data: { from: "/ws/projects", to: "/ws/dashboards" },
    });
  });

  it("reports a change of query parameters to Sentry only, without the hash", async () => {
    await goTo("/ws/projects?page=2#secret");
    expect(posthog.capture).not.toHaveBeenCalled();
    expect(Sentry.addBreadcrumb).toHaveBeenCalledExactlyOnceWith({
      category: "navigation",
      data: { from: "/ws/projects", to: "/ws/projects?page=2" },
    });
  });

  it("stays quiet when PostHog is not in use", async () => {
    posthog.__loaded = false;
    await goTo("/ws/dashboards");
    expect(posthog.capture).not.toHaveBeenCalled();
  });
});
