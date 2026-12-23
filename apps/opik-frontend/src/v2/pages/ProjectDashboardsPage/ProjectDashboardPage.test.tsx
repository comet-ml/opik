import { describe, it, expect, vi, beforeEach } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from "@tanstack/react-router";
import { Dashboard } from "@/types/dashboard";
import ProjectDashboardPage from "./ProjectDashboardPage";
import { redirectOldTemplateLink } from "./projectDashboardRedirects";

const renderedNames: (string | undefined)[] = [];
const renderedContent = vi.fn();

let lifecycle: { dashboard?: Dashboard; isPending: boolean } = {
  isPending: false,
};

vi.mock("@/store/AppStore", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useActiveWorkspaceName: () => "ws",
  useActiveProjectId: () => "p1",
}));
vi.mock("@/api/projects/useProjectById", () => ({
  default: () => ({ data: { name: "Project" }, isPending: false }),
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: { canEditDashboards: true } }),
}));
vi.mock("@/v2/pages-shared/traces/MetricDateRangeSelect", () => ({
  useMetricDateRangeWithQueryAndStorage: () => ({
    dateRange: "past30days",
    handleDateRangeChange: vi.fn(),
    dateRangeValue: "past30days",
  }),
}));
vi.mock("@/v2/pages-shared/dashboards/hooks/useDashboardLifecycle", () => ({
  useDashboardLifecycle: () => ({ ...lifecycle, saveStatus: "idle" }),
}));
vi.mock("@/v2/pages-shared/dashboards/DashboardHeader/DashboardHeader", () => ({
  default: ({ dashboard }: { dashboard?: Dashboard }) => {
    renderedNames.push(dashboard?.name);
    return <h1>{dashboard?.name}</h1>;
  },
}));
vi.mock(
  "@/v2/pages-shared/dashboards/DashboardContent/DashboardContent",
  () => ({
    default: () => {
      renderedContent();
      return <div>Dashboard content</div>;
    },
  }),
);

const dashboard = (projectId?: string) =>
  ({ id: "d1", name: "Costs", project_id: projectId }) as Dashboard;

const renderAt = (dashboardId: string) => {
  const rootRoute = createRootRoute({ component: Outlet });
  const listRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: "/$workspaceName/projects/$projectId/dashboards",
    component: () => <div>Dashboards list</div>,
  });
  const dashboardRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: "/$workspaceName/projects/$projectId/dashboards/$dashboardId",
    component: ProjectDashboardPage,
    beforeLoad: redirectOldTemplateLink,
  });
  const router = createRouter({
    routeTree: rootRoute.addChildren([listRoute, dashboardRoute]),
    history: createMemoryHistory({
      initialEntries: [`/ws/projects/p1/dashboards/${dashboardId}`],
    }),
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return router;
};

const LIST_PATH = "/ws/projects/p1/dashboards";

describe("ProjectDashboardPage", () => {
  beforeEach(() => {
    lifecycle = { isPending: false };
    renderedNames.length = 0;
    renderedContent.mockClear();
  });

  it("renders a dashboard of this project", async () => {
    lifecycle = { isPending: false, dashboard: dashboard("p1") };

    renderAt("d1");

    expect(await screen.findByText("Dashboard content")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Costs" })).toBeInTheDocument();
  });

  it("renders a view with no project", async () => {
    lifecycle = { isPending: false, dashboard: dashboard() };

    renderAt("d1");

    expect(await screen.findByText("Dashboard content")).toBeInTheDocument();
  });

  it("sends a dashboard of another project back to the list without rendering it", async () => {
    lifecycle = { isPending: false, dashboard: dashboard("p2") };

    const router = renderAt("d1");

    await waitFor(() => expect(router.state.location.pathname).toBe(LIST_PATH));
    expect(renderedNames).not.toContain("Costs");
    expect(renderedContent).not.toHaveBeenCalled();
  });

  it("sends an old template link to the list before the dashboard page renders", async () => {
    const router = renderAt("template:project-overview");

    expect(await screen.findByText("Dashboards list")).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(LIST_PATH);
    expect(renderedNames).toEqual([]);
  });

  it("says a missing dashboard is not found", async () => {
    renderAt("d1");

    expect(await screen.findByText("Dashboard not found")).toBeInTheDocument();
  });
});
