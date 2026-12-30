import { afterEach, expect, it, vi } from "vitest";
import { renderHook } from "@testing-library/react";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import useSegment from "./useSegment";

afterEach(() => {
  Reflect.deleteProperty(window, "analytics");
});

it("identifies the user first, then sends the events that were waiting", () => {
  const calls: string[] = [];
  trackEvent(OpikEvent.DASHBOARD_OPENED);

  window.analytics = {
    identify: (user: string) => calls.push(`identify ${user}`),
    track: vi.fn((event: string) => calls.push(event)),
  } as unknown as typeof window.analytics;
  renderHook(() => useSegment("admin"));

  expect(calls).toEqual(["identify admin", "opik_dashboard_opened"]);
});
