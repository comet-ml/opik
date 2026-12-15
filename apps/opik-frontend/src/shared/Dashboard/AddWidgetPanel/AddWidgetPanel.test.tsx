import React from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import AddWidgetPanel from "./AddWidgetPanel";
import usePluginsStore from "@/store/PluginsStore";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { AssistantSidebarBridge } from "@/types/assistant-sidebar";
import { useDashboardStore } from "@/store/DashboardStore";
import { TooltipProvider } from "@/ui/tooltip";
import { CHART_TYPE } from "@/constants/chart";
import { WIDGET_TYPE, WidgetComponents } from "@/types/dashboard";

let enabledToggles: Set<FeatureToggleKeys>;
const permissionsState = vi.hoisted(() => ({ canViewExperiments: true }));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: (key: FeatureToggleKeys) => enabledToggles.has(key),
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: permissionsState }),
}));
vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  trackEvent: vi.fn(),
}));
vi.mock("./WidgetConfigPreview", () => ({ default: () => null }));

const StubEditor = React.forwardRef<
  { submit: () => Promise<boolean> },
  { isEditing?: boolean }
>(({ isEditing }, ref) => {
  React.useImperativeHandle(ref, () => ({ submit: async () => true }));
  return isEditing ? <span>Editing an existing widget</span> : null;
});
StubEditor.displayName = "StubEditor";

const resolver = (type: string): WidgetComponents => ({
  Widget: () => null,
  Editor: StubEditor as never,
  getDefaultConfig: () => ({ chartType: CHART_TYPE.line, source: type }),
  calculateTitle: (config) => `${type} ${String(config.chartType)}`,
  metadata: {
    title: type,
    description: "",
    icon: null,
    category: "general" as never,
  },
});

const renderPanel = (widgetId?: string) =>
  render(
    <TooltipProvider>
      <AddWidgetPanel
        open
        onOpenChange={vi.fn()}
        sectionId="section"
        widgetId={widgetId}
        onSave={vi.fn()}
      />
    </TooltipProvider>,
  );

const ASK_OLLIE = /Ask Ollie/;

describe("AddWidgetPanel", () => {
  beforeEach(() => {
    enabledToggles = new Set([
      FeatureToggleKeys.OLLIE_ENABLED,
      FeatureToggleKeys.CUSTOM_CHARTS_ENABLED_FOR_WORKSPACE,
    ]);
    permissionsState.canViewExperiments = true;
    usePluginsStore.setState({ AssistantSidebar: () => null });
    useDashboardStore.setState({
      widgetResolver: resolver,
      previewWidget: null,
      sections: [
        {
          id: "section",
          title: "Spend",
          widgets: [
            {
              id: "widget",
              type: WIDGET_TYPE.TEXT_MARKDOWN,
              title: "Notes",
              config: {},
            },
          ],
          layout: [],
        },
      ],
    } as never);
  });

  afterEach(() => {
    usePluginsStore.setState({ AssistantSidebar: null });
  });

  it("lists the catalogue in its three groups", () => {
    renderPanel();

    for (const name of [
      "Traces Line chart",
      "Traces Bar chart",
      "Traces Single metric",
      "Experiments Line chart",
      "Experiments Bar chart",
      "Experiments Radar chart",
      "Experiments Leaderboard",
      "Text Markdown",
    ]) {
      expect(screen.getByRole("button", { name })).toBeInTheDocument();
    }
  });

  it("seeds the picked visualization and moves to configuring it", () => {
    renderPanel();

    fireEvent.click(screen.getByRole("button", { name: "Traces Bar chart" }));

    expect(useDashboardStore.getState().previewWidget).toMatchObject({
      type: WIDGET_TYPE.PROJECT_METRICS,
      config: { chartType: CHART_TYPE.bar },
      generatedTitle: `${WIDGET_TYPE.PROJECT_METRICS} ${CHART_TYPE.bar}`,
    });
    expect(screen.getByText("Configure bar chart")).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Add widget" }),
    ).toBeInTheDocument();
  });

  it("goes back to the catalogue", () => {
    renderPanel();

    fireEvent.click(screen.getByRole("button", { name: "Text Markdown" }));
    fireEvent.click(screen.getByRole("button", { name: "Back" }));

    expect(useDashboardStore.getState().previewWidget).toBeNull();
    expect(
      screen.getByRole("button", { name: "Text Markdown" }),
    ).toBeInTheDocument();
  });

  it("disables experiment widgets without experiments access", () => {
    permissionsState.canViewExperiments = false;

    renderPanel();

    expect(
      screen.getByRole("button", { name: "Experiments Leaderboard" }),
    ).toBeDisabled();
    expect(
      screen.getByRole("button", { name: "Traces Line chart" }),
    ).toBeEnabled();
  });

  it("opens an existing widget straight at configuring it", () => {
    renderPanel("widget");

    expect(screen.getByText("Edit widget")).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Save changes" }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Back" })).toBeNull();
    expect(useDashboardStore.getState().previewWidget?.id).toBe("widget");
    expect(screen.getByText("Editing an existing widget")).toBeInTheDocument();
  });

  it("tells the editor it is not editing when a widget is added", () => {
    renderPanel();

    fireEvent.click(screen.getByRole("button", { name: "Traces Bar chart" }));

    expect(screen.queryByText("Editing an existing widget")).toBeNull();
  });

  it.each([
    ["Ollie is off", FeatureToggleKeys.OLLIE_ENABLED],
    [
      "Custom Charts is disabled",
      FeatureToggleKeys.CUSTOM_CHARTS_ENABLED_FOR_WORKSPACE,
    ],
  ])("hides Ask Ollie when %s", (_, toggle) => {
    enabledToggles.delete(toggle);

    renderPanel();

    expect(screen.queryByRole("button", { name: ASK_OLLIE })).toBeNull();
  });

  it("hides Ask Ollie without the assistant sidebar", () => {
    usePluginsStore.setState({ AssistantSidebar: null });

    renderPanel();

    expect(screen.queryByRole("button", { name: ASK_OLLIE })).toBeNull();
  });

  it("hands Ollie the section and the entry id it reports", () => {
    const startConversation = vi.fn();
    window.opikBridge = {
      startConversation,
    } as unknown as AssistantSidebarBridge;

    renderPanel();
    fireEvent.click(screen.getByRole("button", { name: ASK_OLLIE }));

    const [, options] = startConversation.mock.calls[0];
    expect(options).toEqual({
      origin: "describe_widget",
      entryId: expect.any(String),
      section: "Spend",
      sectionId: "section",
    });
    expect(trackEvent).toHaveBeenCalledWith(
      OpikEvent.DASHBOARD_ASK_OLLIE_CLICKED,
      expect.objectContaining({
        entry_id: options.entryId,
        source: "add_widget_panel",
      }),
    );
    delete window.opikBridge;
  });

  it("reports the added widget with its catalogue group", async () => {
    useDashboardStore.setState({
      runtimeConfig: {
        dashboardId: "dash-1",
        dashboardScope: "insights",
        projectIds: ["project-1"],
      },
    } as never);
    renderPanel();

    fireEvent.click(
      screen.getByRole("button", { name: "Experiments Radar chart" }),
    );
    fireEvent.click(screen.getByRole("button", { name: "Add widget" }));

    await waitFor(() =>
      expect(trackEvent).toHaveBeenCalledWith(
        OpikEvent.DASHBOARD_WIDGET_ADDED,
        {
          widget_type: WIDGET_TYPE.EXPERIMENTS_FEEDBACK_SCORES,
          chart_type: CHART_TYPE.radar,
          catalogue_group: "Experiments",
          dashboard_id: "dash-1",
          dashboard_scope: "insights",
          project_id: "project-1",
        },
      ),
    );
  });
});
