import { beforeEach, describe, expect, it } from "vitest";
import { useDashboardStore } from "@/store/DashboardStore";
import { DashboardWidget } from "@/types/dashboard";
import { ArtifactProposal } from "@/types/assistant-sidebar";
import { applyViewVersion } from "./useViewWidgetArtifact";

const proposal = (
  target: Record<string, unknown>,
  payload: Record<string, unknown>,
): ArtifactProposal => ({
  proposalId: "p-1",
  kind: "view",
  target,
  payload,
  summary: "Bar chart",
});

const target = {
  kind: "dashboard_widget",
  dashboardId: "dash-1",
  dashboardKind: "dashboard",
  widgetId: "w-1",
};

const widgetConfig = () =>
  useDashboardStore.getState().sections[0].widgets[0].config;

describe("applyViewVersion", () => {
  beforeEach(() => {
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
                version: 1,
                chart_id: "c-1",
                view_state: { version: 1, state: { tab: "cost" } },
              },
            } as unknown as DashboardWidget,
          ],
          layout: [],
        },
      ],
      runtimeConfig: { dashboardId: "dash-1" } as never,
    });
  });

  it("pins the proposed version on the widget", () => {
    expect(
      applyViewVersion(proposal(target, { view_id: "v-1", version: 2 })),
    ).toBeNull();
    expect(widgetConfig()).toEqual({
      view_id: "v-1",
      version: 2,
      chart_id: "c-1",
    });
    expect(widgetConfig()?.view_state).toBeUndefined();
  });

  it.each([
    ["another dashboard", { ...target, dashboardId: "dash-2" }, "v-1"],
    ["a missing widget", { ...target, widgetId: "w-9" }, "v-1"],
    ["another view", target, "v-2"],
  ])("rejects %s as a target mismatch", (_, proposedTarget, viewId) => {
    expect(
      applyViewVersion(
        proposal(proposedTarget, { view_id: viewId, version: 2 }),
      ),
    ).toBe("target_mismatch");
    expect(widgetConfig()).toMatchObject({ version: 1 });
  });

  it("rejects a malformed payload as invalid", () => {
    expect(
      applyViewVersion(proposal(target, { view_id: "v-1", version: 0 })),
    ).toBe("invalid");
  });
});
