import React from "react";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TooltipProvider } from "@/ui/tooltip";
import { useDashboardStore } from "@/store/DashboardStore";
import useExperimentsList from "@/api/datasets/useExperimentsList";
import useExperimentsGroupsAggregations from "@/api/datasets/useExperimentsGroupsAggregations";
import { DashboardWidget as DashboardWidgetType } from "@/types/dashboard";
import ExperimentsFeedbackScoresWidget from "./ExperimentsFeedbackScoresWidget";

vi.mock("@/api/datasets/useExperimentsList");
vi.mock("@/api/datasets/useExperimentsGroupsAggregations");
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
const groupsMock = vi.mocked(useExperimentsGroupsAggregations);

const scoresWidget = (config: Record<string, unknown>): DashboardWidgetType =>
  ({
    id: "w-1",
    type: "experiments_feedback_scores",
    title: "Scores",
    config,
  }) as unknown as DashboardWidgetType;

const renderWidget = (
  runtimeConfig: Record<string, unknown>,
  config: Record<string, unknown> = {},
) => {
  useDashboardStore.setState({
    sections: [
      {
        id: "s1",
        title: "Section",
        widgets: [scoresWidget(config)],
        layout: [],
      },
    ],
    runtimeConfig: runtimeConfig as never,
  });
  render(
    <TooltipProvider>
      <ExperimentsFeedbackScoresWidget sectionId="s1" widgetId="w-1" />
    </TooltipProvider>,
  );
};

const groupedConfig = {
  groups: [{ id: "g-1", field: "dataset_id", key: "", direction: "" }],
};

describe("ExperimentsFeedbackScoresWidget", () => {
  beforeEach(() => {
    listMock.mockReset();
    groupsMock.mockReset();
    listMock.mockReturnValue({ data: undefined, isPending: false } as never);
    groupsMock.mockReturnValue({ data: undefined, isPending: false } as never);
  });
  afterEach(cleanup);

  it("scopes the experiments list to the dashboard's project", () => {
    renderWidget({ projectIds: ["project-1"] });

    expect(listMock.mock.calls[0][0]).toMatchObject({ projectId: "project-1" });
  });

  it("scopes the grouped aggregations to the dashboard's project", () => {
    renderWidget({ projectIds: ["project-1"] }, groupedConfig);

    expect(groupsMock.mock.calls[0][0]).toMatchObject({
      projectId: "project-1",
    });
  });

  it("lists workspace experiments on a workspace dashboard", () => {
    renderWidget({});

    expect(listMock.mock.calls[0][0].projectId).toBeUndefined();
  });

  it("lets runtime experiment ids win over the project", () => {
    renderWidget({ projectIds: ["project-1"], experimentIds: ["exp-1"] });

    expect(listMock.mock.calls[0][0]).toMatchObject({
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
