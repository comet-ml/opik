import { describe, it, expect, vi } from "vitest";
import { render, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from "@tanstack/react-router";
import ProjectDashboardsPage from "./ProjectDashboardsPage";
import { redirectLegacyDashboardLink } from "./projectDashboardRedirects";

vi.mock("@/store/AppStore", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useActiveWorkspaceName: () => "ws",
  useActiveProjectId: () => "p1",
}));

const renderAt = (url: string) => {
  const rootRoute = createRootRoute({ component: Outlet });
  const listRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: "/$workspaceName/projects/$projectId/dashboards",
    component: ProjectDashboardsPage,
    beforeLoad: redirectLegacyDashboardLink,
  });
  const dashboardRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: "/$workspaceName/projects/$projectId/dashboards/$dashboardId",
    component: () => null,
  });
  const router = createRouter({
    routeTree: rootRoute.addChildren([listRoute, dashboardRoute]),
    history: createMemoryHistory({ initialEntries: [url] }),
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return router;
};

describe("ProjectDashboardsPage", () => {
  it("redirects an old dashboardId link to the dashboard path and keeps the rest of the search", async () => {
    const router = renderAt(
      "/ws/projects/p1/dashboards?dashboardId=d1&dashboard_time_range=past7days",
    );

    await waitFor(() =>
      expect(router.state.location.pathname).toBe(
        "/ws/projects/p1/dashboards/d1",
      ),
    );
    expect(router.state.location.search).toEqual({
      dashboard_time_range: "past7days",
    });
  });
});
