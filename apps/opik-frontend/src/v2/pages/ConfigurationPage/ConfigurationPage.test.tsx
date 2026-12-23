import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import ConfigurationPage from "./ConfigurationPage";

const state = vi.hoisted(() => ({
  tab: "cost-center" as string | undefined,
  toggles: {} as Partial<Record<string, boolean>>,
  withMembersTab: false,
  setTab: vi.fn(),
}));

vi.mock("use-query-params", () => ({
  StringParam: {},
  useQueryParam: () => [state.tab, state.setTab],
}));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: (key: string) => state.toggles[key] ?? false,
}));

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (s: Record<string, unknown>) => unknown) =>
    selector(
      state.withMembersTab
        ? {
            CollaboratorsTabTrigger: () => null,
            CollaboratorsTab: () => <div>members content</div>,
          }
        : { CollaboratorsTabTrigger: null, CollaboratorsTab: null },
    ),
}));

vi.mock(
  "@/v2/pages/ConfigurationPage/FeedbackDefinitionsTab/FeedbackDefinitionsTab",
  () => ({ default: () => <div>feedback definitions content</div> }),
);
vi.mock("@/v2/pages/ConfigurationPage/EnvironmentsTab/EnvironmentsTab", () => ({
  default: () => <div>environments content</div>,
}));
vi.mock("@/v2/pages/ConfigurationPage/AIProvidersTab/AIProvidersTab", () => ({
  default: () => <div>ai providers content</div>,
}));
vi.mock("./WorkspacePreferencesTab/WorkspacePreferencesTab", () => ({
  default: () => <div>workspace preferences content</div>,
}));
vi.mock("./CostCenterTab/CostCenterTab", () => ({
  default: () => <div>cost center content</div>,
}));

describe("ConfigurationPage", () => {
  beforeEach(() => {
    state.tab = "cost-center";
    state.toggles = {};
    state.withMembersTab = false;
    state.setTab.mockReset();
  });

  it("opens the Cost center tab from the link when cost_center_enabled is on", () => {
    state.toggles = { [FeatureToggleKeys.COST_CENTER_ENABLED]: true };

    render(<ConfigurationPage />);

    expect(screen.getByText("cost center content")).toBeTruthy();
    expect(screen.getByRole("tab", { name: /Cost center/ })).toBeTruthy();
  });

  it("shows the Cost center tab when cost_center_enabled is on, whatever plugin tabs are installed", () => {
    state.toggles = { [FeatureToggleKeys.COST_CENTER_ENABLED]: true };
    state.withMembersTab = true;

    render(<ConfigurationPage />);

    expect(screen.getByText("cost center content")).toBeTruthy();
    expect(screen.getByRole("tab", { name: /Cost center/ })).toBeTruthy();
  });

  it("hides the Cost center tab when cost_center_enabled is off", () => {
    state.tab = "ai-provider";

    render(<ConfigurationPage />);

    expect(screen.getByText("ai providers content")).toBeTruthy();
    expect(screen.queryByRole("tab", { name: /Cost center/ })).toBeNull();
  });

  it("shows the default tab for a cost-center link when cost_center_enabled is off, without rewriting the link", () => {
    render(<ConfigurationPage />);

    expect(screen.getByText("feedback definitions content")).toBeTruthy();
    expect(screen.queryByText("cost center content")).toBeNull();
    expect(state.setTab).not.toHaveBeenCalled();
  });
});
