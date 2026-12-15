import React from "react";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TooltipProvider } from "@/ui/tooltip";
import { useDashboardStore } from "@/store/DashboardStore";
import useExperimentsList from "@/api/datasets/useExperimentsList";
import { DashboardWidget as DashboardWidgetType } from "@/types/dashboard";
import ExperimentsLeaderboardWidget from "./ExperimentsLeaderboardWidget";

vi.mock("@/api/datasets/useExperimentsList");
vi.mock("@/shared/Dashboard/DashboardWidget/DashboardWidget", () => {
  const Pass = ({ children }: { children?: React.ReactNode }) => (
    <>{children}</>
  );
  const State = ({ title, message }: { title: string; message: string }) => (
    <div>
      {title}: {message}
    </div>
  );
  return {
    default: Object.assign(Pass, {
      PreviewHeader: () => null,
      Header: ({ titleAdornment }: { titleAdornment?: React.ReactNode }) => (
        <>{titleAdornment}</>
      ),
      DragHandle: () => null,
      ActionsMenu: () => null,
      Content: Pass,
      EmptyState: Object.assign(State, { EditAction: () => null }),
    }),
  };
});

const listMock = vi.mocked(useExperimentsList);

const leaderboardWidget = {
  id: "w-1",
  type: "experiment_leaderboard",
  title: "Leaderboard",
  config: { enableRanking: false },
} as unknown as DashboardWidgetType;

const renderWidget = (runtimeConfig: Record<string, unknown>) => {
  useDashboardStore.setState({
    sections: [
      {
        id: "s1",
        title: "Section",
        widgets: [leaderboardWidget],
        layout: [],
      },
    ],
    runtimeConfig: runtimeConfig as never,
  });
  render(
    <TooltipProvider>
      <ExperimentsLeaderboardWidget sectionId="s1" widgetId="w-1" />
    </TooltipProvider>,
  );
};

const lastListCall = () => listMock.mock.calls[0];

describe("ExperimentsLeaderboardWidget", () => {
  beforeEach(() => {
    listMock.mockReset();
    listMock.mockReturnValue({ data: undefined, isPending: false } as never);
  });
  afterEach(cleanup);

  it("scopes the experiments to the dashboard's project", () => {
    renderWidget({ projectIds: ["project-1"] });

    expect(lastListCall()[0]).toMatchObject({ projectId: "project-1" });
  });

  it("lists workspace experiments on a workspace dashboard", () => {
    renderWidget({});

    expect(lastListCall()[0].projectId).toBeUndefined();
  });

  it("lets runtime experiment ids win over the project", () => {
    renderWidget({ projectIds: ["project-1"], experimentIds: ["exp-1"] });

    expect(lastListCall()[0]).toMatchObject({
      projectId: undefined,
      experimentIds: ["exp-1"],
    });
  });

  it("tags the widget as ignoring the dashboard time range", () => {
    renderWidget({ projectIds: ["project-1"] });

    expect(screen.getByText("Ignores time range")).toBeTruthy();
  });

  it("drops the tag where the page has no time range", () => {
    renderWidget({ experimentIds: ["exp-1"] });

    expect(screen.queryByText("Ignores time range")).toBeNull();
  });
});
