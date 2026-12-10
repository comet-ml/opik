import { describe, it, expect, beforeEach, vi } from "vitest";
import { act, renderHook } from "@testing-library/react";
import useAppStore from "@/store/AppStore";
import { MAX_DASHBOARD_PINS } from "@/lib/dashboard/utils";
import useDashboardPins from "./useDashboardPins";

const toast = vi.fn();

vi.mock("@/ui/use-toast", () => ({ useToast: () => ({ toast }) }));

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  trackEvent: vi.fn(),
}));

describe("useDashboardPins", () => {
  beforeEach(() => {
    localStorage.clear();
    toast.mockClear();
    useAppStore.setState({ activeWorkspaceName: "ws" });
  });

  it(`refuses to pin more than ${MAX_DASHBOARD_PINS} dashboards and says why`, () => {
    const { result } = renderHook(() => useDashboardPins());
    for (let i = 0; i < MAX_DASHBOARD_PINS; i++) {
      act(() => result.current.pin(`d${i}`, "table"));
    }

    act(() => result.current.pin("one-too-many", "table"));

    expect(result.current.ids).toHaveLength(MAX_DASHBOARD_PINS);
    expect(result.current.isPinned("one-too-many")).toBe(false);
    expect(toast).toHaveBeenCalledOnce();
  });

  it("pins again after an unpin frees a slot", () => {
    const { result } = renderHook(() => useDashboardPins());
    for (let i = 0; i < MAX_DASHBOARD_PINS; i++) {
      act(() => result.current.pin(`d${i}`, "table"));
    }

    act(() => result.current.unpin("d0", "table"));
    act(() => result.current.pin("next", "table"));

    expect(result.current.isPinned("next")).toBe(true);
    expect(toast).not.toHaveBeenCalled();
  });
});
