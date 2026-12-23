import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import ConfigurationPage from "./ConfigurationPage";

const state = vi.hoisted(() => ({
  tab: "cost-center" as string | undefined,
  insideComet: false,
  setTab: vi.fn(),
}));

vi.mock("use-query-params", () => ({
  StringParam: {},
  useQueryParam: () => [state.tab, state.setTab],
}));

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (s: Record<string, unknown>) => unknown) =>
    selector(
      state.insideComet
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
    state.insideComet = false;
    state.setTab.mockReset();
  });

  it("opens the Cost center tab from the link in self-hosted Opik", () => {
    render(<ConfigurationPage />);

    expect(screen.getByText("cost center content")).toBeTruthy();
    expect(screen.getByRole("tab", { name: /Cost center/ })).toBeTruthy();
  });

  it("hides the Cost center tab inside Comet", () => {
    state.tab = "ai-provider";
    state.insideComet = true;

    render(<ConfigurationPage />);

    expect(screen.getByText("ai providers content")).toBeTruthy();
    expect(screen.queryByRole("tab", { name: /Cost center/ })).toBeNull();
  });

  it("shows the default tab for a cost-center link inside Comet, without rewriting the link", () => {
    state.insideComet = true;

    render(<ConfigurationPage />);

    expect(screen.getByText("feedback definitions content")).toBeTruthy();
    expect(screen.queryByText("cost center content")).toBeNull();
    expect(state.setTab).not.toHaveBeenCalled();
  });
});
