import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import useAppStore from "@/store/AppStore";
import { OpikEvent, sendWaitingEvents, trackEvent } from "./tracking";

const track = vi.fn();

describe("trackEvent", () => {
  beforeEach(() => {
    track.mockClear();
    window.analytics = { track } as unknown as typeof window.analytics;
  });

  afterEach(() => {
    useAppStore.setState({ activeWorkspaceName: "" });
  });

  // The Ollie service events key on `workspace`; without the same key here the two families cannot be
  // joined - OPIK-7991.
  it("sends the active workspace with every event", () => {
    useAppStore.setState({ activeWorkspaceName: "acme" });

    trackEvent(OpikEvent.DIAGNOSTICS_RUN_CLICKED, { project_id: "p1" });

    expect(track).toHaveBeenCalledWith(
      "opik_diagnostics_run_clicked",
      expect.objectContaining({ project_id: "p1", workspace: "acme" }),
    );
  });

  it("sends no workspace value, rather than an empty one, when none is active", () => {
    // The store defaults to "". The key is still present, as undefined, and drops out when serialized.
    trackEvent(OpikEvent.DIAGNOSTICS_RUN_CLICKED, { project_id: "p1" });

    expect(track.mock.calls[0][1].workspace).toBeUndefined();
  });

  describe("before Segment has started", () => {
    const segmentStarts = () => {
      window.analytics = { track } as unknown as typeof window.analytics;
      sendWaitingEvents();
    };

    beforeEach(() => {
      Reflect.deleteProperty(window, "analytics");
    });

    it("keeps events, with the workspace they happened in, and sends each one once", () => {
      useAppStore.setState({ activeWorkspaceName: "acme" });
      trackEvent(OpikEvent.DASHBOARD_OPENED, { dashboard_id: "d1" });
      useAppStore.setState({ activeWorkspaceName: "other" });

      segmentStarts();
      sendWaitingEvents();

      expect(track).toHaveBeenCalledExactlyOnceWith(
        "opik_dashboard_opened",
        expect.objectContaining({ dashboard_id: "d1", workspace: "acme" }),
      );
    });

    it("keeps a limited number of events, for installs without Segment", () => {
      for (let i = 0; i < 500; i++) trackEvent(OpikEvent.DASHBOARD_OPENED);

      segmentStarts();

      expect(track).toHaveBeenCalledTimes(50);
    });
  });
});
