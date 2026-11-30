import { describe, it, expect, vi } from "vitest";
import { render, waitFor } from "@testing-library/react";
import {
  AnyRoute,
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouteComponent,
  RouterProvider,
} from "@tanstack/react-router";
import { createV1RedirectRoutes } from "@/v2/redirect/v1RedirectConfig";
import RedirectProjects from "@/v2/redirect/RedirectProjects";
import AlertNestedRoute from "@/v2/pages/AlertsPage/AddEditAlertPage/AlertNestedRoute";

const ACTIVE_PROJECT_ID = "proj-active";
const EXPERIMENT_PROJECT_ID = "proj-exp";
let mockWorkspaceName = "";

vi.mock("@/store/AppStore", () => {
  const getState = () => ({ activeWorkspaceName: mockWorkspaceName });
  const useAppStore = Object.assign(
    (selector: (state: ReturnType<typeof getState>) => unknown) =>
      selector(getState()),
    { getState },
  );
  return {
    default: useAppStore,
    useActiveWorkspaceName: () => mockWorkspaceName,
    useActiveProjectId: () => ACTIVE_PROJECT_ID,
    useIsProjectLoading: () => false,
  };
});

vi.mock("@/api/datasets/useExperimentById", () => ({
  default: () => ({
    data: { project_id: EXPERIMENT_PROJECT_ID },
    isLoading: false,
  }),
}));

vi.mock("@/api/projects/useProjectByName", () => ({
  default: () => ({ data: undefined, isPending: true }),
}));

vi.mock("use-query-params", () => ({
  StringParam: {},
  useQueryParams: () => [{ id: "proj-by-id" }],
}));

vi.mock("@/shared/Loader/Loader", () => ({
  default: () => null,
}));

// `basepath` is "/opik" on cloud and "/" on OSS; `prefix` is what it adds in
// front of the workspace segment of a URL.
type Deployment = {
  label: string;
  basepath: string;
  prefix: string;
  workspaceName: string;
};

// Minimal route tree mirroring the real workspace and project-scoped routes
// these redirects target.
async function navigateFrom(
  { basepath, prefix, workspaceName }: Deployment,
  path: string,
) {
  mockWorkspaceName = workspaceName;

  const leaf = (
    parent: AnyRoute,
    routePath: string,
    component: RouteComponent = () => null,
  ) =>
    createRoute({ getParentRoute: () => parent, path: routePath, component });

  const rootRoute = createRootRoute({ component: Outlet });
  const wsRoute = leaf(rootRoute, "/$workspaceName", Outlet);
  const projectRoute = leaf(wsRoute, "/projects/$projectId", Outlet);
  const alertsRoute = leaf(projectRoute, "/alerts", AlertNestedRoute);
  const redirectRoute = leaf(wsRoute, "/redirect", Outlet);

  const routeTree = rootRoute.addChildren([
    wsRoute.addChildren([
      projectRoute.addChildren([
        leaf(projectRoute, "/home"),
        leaf(projectRoute, "/test-suites/$suiteId/items"),
        leaf(projectRoute, "/experiments/$datasetId/compare"),
        leaf(projectRoute, "/optimizations/$datasetId/compare"),
        alertsRoute.addChildren([leaf(alertsRoute, "/")]),
      ]),
      leaf(wsRoute, "/configuration"),
      redirectRoute.addChildren([
        leaf(redirectRoute, "/projects", RedirectProjects),
      ]),
      ...createV1RedirectRoutes(wsRoute),
    ]),
  ]);

  const router = createRouter({
    routeTree,
    basepath,
    history: createMemoryHistory({
      initialEntries: [`${prefix}/${workspaceName}${path}`],
    }),
  });

  await router.load();
  render(<RouterProvider router={router} />);
  return router;
}

// The SDK links go through /v1/session/redirect/*, whose Location is one of
// these workspace-level paths (see RedirectService on the backend).
const CASES = [
  {
    name: "SDK dataset link",
    from: "/datasets/ds-1/items",
    to: `/projects/${ACTIVE_PROJECT_ID}/test-suites/ds-1/items`,
  },
  {
    name: "SDK experiment link",
    from: "/experiments/ds-1/compare?experiments=%5B%22exp-1%22%5D",
    to: `/projects/${EXPERIMENT_PROJECT_ID}/experiments/ds-1/compare`,
  },
  {
    name: "SDK optimization link",
    from: "/optimizations/ds-1/compare?optimizations=%5B%22opt-1%22%5D",
    to: `/projects/${ACTIVE_PROJECT_ID}/optimizations/ds-1/compare`,
  },
  {
    name: "SDK project-by-id link",
    from: "/redirect/projects?id=proj-by-id",
    to: "/projects/proj-by-id/home",
  },
  {
    name: "project alerts root",
    from: `/projects/${ACTIVE_PROJECT_ID}/alerts`,
    to: "/configuration",
  },
];

const CLOUD = { label: "cloud", basepath: "/opik", prefix: "/opik" };
const OSS = { label: "OSS", basepath: "/", prefix: "" };

const DEPLOYMENTS: Deployment[] = [
  // Regression: TanStack strips the basepath from `to` with an unbounded
  // prefix replace, so a literal "/opik-testing/..." became "/-testing/...".
  { ...CLOUD, workspaceName: "opik-testing" },
  { ...CLOUD, workspaceName: "acme" },
  { ...OSS, workspaceName: "opik" },
  { ...OSS, workspaceName: "default" },
];

describe.each(DEPLOYMENTS)(
  "workspace redirects — $label (basepath $basepath), workspace $workspaceName",
  (deployment) => {
    const { prefix, workspaceName } = deployment;

    it.each(CASES)("$name keeps the workspace name", async ({ from, to }) => {
      const router = await navigateFrom(deployment, from);

      await waitFor(() =>
        expect(router.state.location.pathname).toBe(
          `${prefix}/${workspaceName}${to}`,
        ),
      );
    });

    it("keeps the query params of an SDK experiment link", async () => {
      const router = await navigateFrom(
        deployment,
        "/experiments/ds-1/compare?experiments=%5B%22exp-1%22%5D",
      );

      await waitFor(() =>
        expect(router.state.location.search).toEqual({
          experiments: ["exp-1"],
        }),
      );
    });

    it("opens the alerts tab of the configuration page", async () => {
      const router = await navigateFrom(
        deployment,
        `/projects/${ACTIVE_PROJECT_ID}/alerts`,
      );

      await waitFor(() =>
        expect(router.state.location.search).toEqual({ tab: "alerts" }),
      );
    });
  },
);
