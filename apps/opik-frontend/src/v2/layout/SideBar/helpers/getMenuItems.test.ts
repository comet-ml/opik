import { describe, expect, it } from "vitest";
import getMenuItems from "./getMenuItems";

const getItemIds = (showTopics: boolean) =>
  getMenuItems({
    projectId: "project-1",
    canViewExperiments: true,
    canViewDatasets: true,
    canViewDashboards: true,
    canViewPrompts: true,
    canUsePlayground: true,
    canViewAgentPlayground: true,
    canViewOptimizationRuns: true,
    canViewOnlineEvaluationRules: true,
    canViewAlerts: true,
    showHomePage: true,
    showOlliePage: true,
    showDiagnostics: true,
    showTopics,
  }).flatMap((group) => group.items.map((item) => item.id));

describe("getMenuItems", () => {
  it("shows the Topics item when Topics are on", () => {
    expect(getItemIds(true)).toContain("topics");
  });

  it("hides the Topics item when Topics are off", () => {
    expect(getItemIds(false)).not.toContain("topics");
  });
});
