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

const ACTIVE_PROJECT_ID = "proj-active";
const EXPERIMENT_PROJECT_ID = "proj-exp";
const TRACE_ID = "01a2bc90-d32d-760c-9e4d-2c8456220a9e";
let mockWorkspaceName = "";
let mockQuery: Record<string, string> = {};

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
  default: (_: unknown, { enabled }: { enabled: boolean }) =>
    enabled
      ? { data: { id: "proj-by-name" }, isPending: false }
      : { data: undefined, isPending: true },
}));

vi.mock("use-query-params", () => ({
  StringParam: {},
  useQueryParams: () => [mockQuery],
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
  mockQuery = Object.fromEntries(
    new URL(path, "http://localhost").searchParams,
  );

  const leaf = (
    parent: AnyRoute,
    routePath: string,
    component: RouteComponent = () => null,
  ) =>
    createRoute({ getParentRoute: () => parent, path: routePath, component });

  const rootRoute = createRootRoute({ component: Outlet });
  const wsRoute = leaf(rootRoute, "/$workspaceName", Outlet);
  const projectRoute = leaf(wsRoute, "/projects/$projectId", Outlet);
  const redirectRoute = leaf(wsRoute, "/redirect", Outlet);

  const routeTree = rootRoute.addChildren([
    wsRoute.addChildren([
      projectRoute.addChildren([
        leaf(projectRoute, "/home"),
        leaf(projectRoute, "/logs"),
        leaf(projectRoute, "/test-suites/$suiteId/items"),
        leaf(projectRoute, "/experiments/$datasetId/compare"),
        leaf(projectRoute, "/optimizations/$datasetId/compare"),
      ]),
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
    name: "SDK project-by-name link",
    from: "/redirect/projects?name=my-project",
    to: "/projects/proj-by-name/home",
  },
];

const PROJECT_LINK_CASES = [
  {
    name: "a project name and a trace",
    from: `/redirect/projects?name=my-project&trace=${TRACE_ID}`,
    to: "/projects/proj-by-name/logs",
    search: { trace: TRACE_ID },
  },
  {
    name: "a project id and a trace",
    from: `/redirect/projects?id=proj-by-id&trace=${TRACE_ID}`,
    to: "/projects/proj-by-id/logs",
    search: { trace: TRACE_ID },
  },
  {
    name: "a project name only",
    from: "/redirect/projects?name=my-project",
    to: "/projects/proj-by-name/home",
    search: {},
  },
  {
    name: "a project id only",
    from: "/redirect/projects?id=proj-by-id",
    to: "/projects/proj-by-id/home",
    search: {},
  },
  {
    name: "an empty trace",
    from: "/redirect/projects?name=my-project&trace=",
    to: "/projects/proj-by-name/home",
    search: {},
  },
  {
    name: "a trace that is not an id",
    from: "/redirect/projects?name=my-project&trace=..%2F..%2Fhome",
    to: "/projects/proj-by-name/home",
    search: {},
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

    it.each(PROJECT_LINK_CASES)(
      "opens a project link with $name",
      async ({ from, to, search }) => {
        const router = await navigateFrom(deployment, from);

        await waitFor(() =>
          expect(router.state.location.pathname).toBe(
            `${prefix}/${workspaceName}${to}`,
          ),
        );
        expect(router.state.location.search).toEqual(search);
      },
    );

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
  },
);
