import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { useDashboardStore } from "@/store/DashboardStore";
import { DashboardWidget } from "@/types/dashboard";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import useViewVersionSwitch from "./useViewVersionSwitch";

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  trackEvent: vi.fn(),
}));

const pinnedVersion = () =>
  useDashboardStore.getState().sections[0].widgets[0].config;

describe("useViewVersionSwitch", () => {
  it("pins the chosen version and drops the old version's view state once confirmed", () => {
    useDashboardStore.setState({
      sections: [
        {
          id: "s1",
          title: "Section",
          widgets: [
            {
              id: "w-1",
              type: "view",
              title: "View",
              config: {
                view_id: "v-1",
                version: 3,
                extra: true,
                view_state: { version: 3, state: { a: 1 } },
              },
            } as unknown as DashboardWidget,
          ],
          layout: [],
        },
      ],
      runtimeConfig: { dashboardId: "dash-1" } as never,
    });
    const { result } = renderHook(() =>
      useViewVersionSwitch({
        sectionId: "s1",
        widgetId: "w-1",
        viewId: "v-1",
        version: 3,
      }),
    );

    act(() => result.current.setPendingVersion(1));
    expect(pinnedVersion()).toMatchObject({ version: 3 });

    act(() => result.current.confirm());

    expect(pinnedVersion()).toEqual({
      view_id: "v-1",
      version: 1,
      extra: true,
      view_state: undefined,
    });
    expect(result.current.pendingVersion).toBeNull();
    expect(trackEvent).toHaveBeenCalledWith(
      OpikEvent.DASHBOARD_VIEW_WIDGET_VERSION_CHANGED,
      expect.objectContaining({ from_version: 3, to_version: 1 }),
    );
  });
});
