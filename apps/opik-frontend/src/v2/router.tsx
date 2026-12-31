import React, { lazy } from "react";
import * as Sentry from "@sentry/react";
import posthog from "posthog-js";
import {
  createRootRoute,
  createRoute,
  createRouter,
  Navigate,
  Outlet,
  ScrollRestoration,
} from "@tanstack/react-router";

import WorkspaceGuard from "@/v2/layout/WorkspaceGuard/WorkspaceGuard";
import ExperimentsPageGuard from "@/v2/layout/ExperimentsPageGuard";
import DashboardsPageGuard from "@/v2/layout/DashboardsPageGuard";
import GuardrailsPageGuard from "@/v2/layout/GuardrailsPageGuard";
import PlaygroundPageGuard from "@/v2/layout/PlaygroundPageGuard";
import OptimizationsPageGuard from "@/v2/layout/OptimizationsPageGuard";
import DatasetsPageGuard from "@/v2/layout/DatasetsPageGuard";
import SMEPageLayout from "@/v2/layout/SMEPageLayout/SMEPageLayout";
import ExperimentsPage from "@/v2/pages/ExperimentsPage/ExperimentsPage";
const CompareExperimentsPage = lazy(
  () => import("@/v2/pages/CompareExperimentsPage/CompareExperimentsPage"),
);
import HomePage from "@/v2/pages/HomePage/HomePage";
import PartialPageLayout from "@/v2/layout/PartialPageLayout/PartialPageLayout";
import EmptyPageLayout from "@/v2/layout/EmptyPageLayout/EmptyPageLayout";
import ProjectPage from "@/v2/pages/ProjectPage/ProjectPage";
import ProjectsPage from "@/v2/pages/ProjectsPage/ProjectsPage";
import LogsPage from "@/v2/pages/LogsPage/LogsPage";
import SignalsPage from "@/v2/pages/SignalsPage/SignalsPage";
import TopicsPage from "@/v2/pages/TopicsPage/TopicsPage";
import RedirectProjects from "@/v2/redirect/RedirectProjects";
import RedirectDatasets from "@/v2/redirect/RedirectDatasets";
import { createV1RedirectRoutes } from "@/v2/redirect/v1RedirectConfig";
import usePluginsStore from "@/store/PluginsStore";
import RouteErrorFallback from "@/v2/layout/RouteErrorFallback/RouteErrorFallback";
import useChunkReloadStore from "@/store/ChunkReloadStore";
const PlaygroundPage = lazy(
  () => import("@/v2/pages/PlaygroundPage/PlaygroundPage"),
);
import useAppStore from "@/store/AppStore";
import Loader from "@/shared/Loader/Loader";
import ConfigurationPage from "@/v2/pages/ConfigurationPage/ConfigurationPage";
import NewQuickstart from "@/v2/pages/GetStartedPage/NewQuickstart";
import AutomationLogsPage from "@/v2/pages/AutomationLogsPage/AutomationLogsPage";
import OnlineEvaluationPageGuard from "@/v2/layout/OnlineEvaluationPageGuard";
import OnlineEvaluationPage from "@/v2/pages/OnlineEvaluationPage/OnlineEvaluationPage";
import OnlineEvaluationRulePage from "@/v2/pages/OnlineEvaluationRulePage/OnlineEvaluationRulePage";
import AnnotationQueuesPage from "@/v2/pages/AnnotationQueuesPage/AnnotationQueuesPage";
import AnnotationQueuePage from "@/v2/pages/AnnotationQueuePage/AnnotationQueuePage";
import AgentPlaygroundPageGuard from "@/v2/layout/AgentPlaygroundPageGuard";
import PairingPage from "@/v2/pages/PairingPage/PairingPage";
import PairRouteWorkspaceGuard from "@/shared/PairRouteWorkspaceGuard/PairRouteWorkspaceGuard";
import { createOAuthConsentRoute } from "@/shared/OAuthConsentPage/createOAuthConsentRoute";
import OptimizationsPage from "@/v2/pages/OptimizationsPage/OptimizationsPage";
import OptimizationPage from "@/v2/pages/OptimizationPage/OptimizationPage";
import OptimizationCompareRedirect from "@/v2/pages/OptimizationPage/OptimizationCompareRedirect";
import TrialsRedirect from "@/v2/pages/OptimizationPage/TrialsRedirect";
import OptimizationsNewRedirect from "@/v2/pages/OptimizationPage/OptimizationsNewRedirect";
import AlertEditPageGuard from "@/v2/layout/AlertEditPageGuard/AlertEditPageGuard";
import AlertsPageGuard from "@/v2/layout/AlertsPageGuard";
import PromptsPageGuard from "@/v2/layout/PromptsPageGuard";
import DashboardPage from "@/v2/pages/DashboardPage/DashboardPage";
import DashboardsPage from "@/v2/pages/DashboardsPage/DashboardsPage";
import {
  projectDashboardsSidebar,
  workspaceDashboardsSidebar,
} from "@/v2/pages-shared/dashboards/dashboardsSidebar";
import GuardrailsPage from "@/v2/pages/GuardrailsPage/GuardrailsPage";
import DatasetsPage from "@/v2/pages/DatasetsPage/DatasetsPage";
import DatasetDetailPage from "@/v2/pages-shared/datasets/DatasetDetailPage/DatasetDetailPage";
import TestSuitesPage from "@/v2/pages/TestSuitesPage/TestSuitesPage";
import TestSuiteItemsPage from "@/v2/pages/TestSuiteItemsPage/TestSuiteItemsPage";
import DatasetItemsPage from "@/v2/pages/DatasetItemsPage/DatasetItemsPage";
import PromptsPage from "@/v2/pages/PromptsPage/PromptsPage";
import PromptPage from "@/v2/pages/PromptPage/PromptPage";

import OlliePage from "@/v2/pages/OlliePage/OlliePage";
import ProjectHomePage from "@/v2/pages/ProjectHomePage/ProjectHomePage";
import TracesTabRedirect from "@/v2/redirect/TracesTabRedirect";
import ProjectDashboardsPage from "@/v2/pages/ProjectDashboardsPage/ProjectDashboardsPage";
import ProjectDashboardPage from "@/v2/pages/ProjectDashboardsPage/ProjectDashboardPage";
import {
  redirectLegacyDashboardLink,
  redirectOldTemplateLink,
} from "@/v2/pages/ProjectDashboardsPage/projectDashboardRedirects";
import { installBrowserBackGuard } from "@/lib/browserBackGuard";

const TanStackRouterDevtools =
  process.env.NODE_ENV === "production"
    ? () => null
    : React.lazy(() =>
        import("@tanstack/router-devtools").then((res) => ({
          default: res.TanStackRouterDevtools,
        })),
      );

const rootRoute = createRootRoute({
  component: () => (
    <>
      <ScrollRestoration />
      <Outlet />
      <TanStackRouterDevtools />
    </>
  ),
});

const workspaceGuardRoute = createRoute({
  id: "workspaceGuard",
  getParentRoute: () => rootRoute,
  component: WorkspaceGuard,
});

const workspaceGuardPartialLayoutRoute = createRoute({
  id: "workspaceGuardPartialLayout",
  getParentRoute: () => rootRoute,
  component: () => <WorkspaceGuard Layout={PartialPageLayout} />,
});

const workspaceGuardSMELayoutRoute = createRoute({
  id: "workspaceGuardSMELayout",
  getParentRoute: () => rootRoute,
  component: () => <WorkspaceGuard Layout={SMEPageLayout} />,
});

const workspaceGuardEmptyLayoutRoute = createRoute({
  id: "workspaceGuardEmptyLayout",
  getParentRoute: () => rootRoute,
  component: () => <WorkspaceGuard Layout={EmptyPageLayout} />,
});

// ----------- pairing (root-level, no layout)
// TanStack strips the router basepath before matching, so the canonical
// route is basepath-relative: "/pair/v1" covers cloud (basepath "/opik"
// → URL "/opik/pair/v1" strips to "/pair/v1").
//
// The legacy "/opik/pair/v1" alias below is an OSS-only fallback: the
// Python SDK hardcodes "{origin}/opik/pair/v1" regardless of deployment
// (see sdks/python/src/opik/cli/pairing.py), so on OSS (basepath "/") the
// "/opik/" prefix isn't stripped and the router sees "/opik/pair/v1".
// TODO: make the Python SDK build basepath-aware pairing URLs and drop
// this alias once shipped CLI versions roll over.
const PairRouteComponent = () => (
  <PairRouteWorkspaceGuard>
    <PairingPage />
  </PairRouteWorkspaceGuard>
);
const pairingRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/pair/v1",
  component: PairRouteComponent,
});
const pairingRouteOssAlias = createRoute({
  getParentRoute: () => rootRoute,
  path: "/opik/pair/v1",
  component: PairRouteComponent,
});

// ----------- MCP OAuth consent (root-level, no workspace guard, no layout)
// Browser lands here after the backend's GET /oauth/authorize 302-redirects with the OAuth
// request parameters preserved. The page reads them from window.location.search.
const oauthConsentRoute = createOAuthConsentRoute(rootRoute);

// ----------- base redirect
const baseRoute = createRoute({
  path: "/",
  getParentRoute: () => workspaceGuardRoute,
  component: () => (
    <Navigate
      to="/$workspaceName/home"
      params={{ workspaceName: useAppStore.getState().activeWorkspaceName }}
    />
  ),
});

// ----------- home (redirects to the workspace Projects tab)
const homeRoute = createRoute({
  path: "/$workspaceName/home",
  getParentRoute: () => workspaceGuardRoute,
  component: HomePage,
});

const workspaceRoute = createRoute({
  path: "/$workspaceName",
  getParentRoute: () => workspaceGuardRoute,
});

const workspaceIndexRoute = createRoute({
  path: "/",
  getParentRoute: () => workspaceRoute,
  component: () => (
    <Navigate
      to="/$workspaceName/home"
      params={{ workspaceName: useAppStore.getState().activeWorkspaceName }}
    />
  ),
});

// ----------- quickstart
const quickstartRoute = createRoute({
  path: "/$workspaceName/quickstart",
  getParentRoute: () => workspaceGuardPartialLayoutRoute,
  component: () => (
    <Navigate
      to="/$workspaceName/home"
      params={{ workspaceName: useAppStore.getState().activeWorkspaceName }}
    />
  ),
});

// ----------- get started
const getStartedRoute = createRoute({
  path: "/$workspaceName/get-started",
  getParentRoute: () => workspaceGuardPartialLayoutRoute,
  component: NewQuickstart,
  staticData: {
    hideUpgradeButton: true,
  },
});

// ═══════════════════════════════════════════════════════════════
// PROJECTS (workspace-level management + project-scoped routes)
// /$workspaceName/projects/...
// ═══════════════════════════════════════════════════════════════

const projectsRoute = createRoute({
  path: "/projects",
  getParentRoute: () => workspaceRoute,
});

const projectsListRoute = createRoute({
  path: "/",
  getParentRoute: () => projectsRoute,
  component: ProjectsPage,
  staticData: {
    title: "Projects",
  },
});

const projectScopedRoute = createRoute({
  path: "/$projectId",
  getParentRoute: () => projectsRoute,
  component: ProjectPage,
  staticData: {
    param: "projectId",
  },
});

// ----------- project home (project-scoped)
const projectHomeRoute = createRoute({
  path: "/home",
  getParentRoute: () => projectScopedRoute,
  component: ProjectHomePage,
});

// ----------- ollie (project-scoped)
const ollieRoute = createRoute({
  path: "/ollie",
  getParentRoute: () => projectScopedRoute,
  component: OlliePage,
});

// ----------- logs (project-scoped)
const logsRoute = createRoute({
  path: "/logs",
  getParentRoute: () => projectScopedRoute,
  component: LogsPage,
  staticData: {
    title: "Logs",
  },
});

// ----------- diagnostics (project-scoped)
const diagnosticsRoute = createRoute({
  path: "/diagnostics",
  getParentRoute: () => projectScopedRoute,
  component: SignalsPage,
  staticData: {
    title: "Diagnostics",
  },
});

const diagnosticsResolvedRoute = createRoute({
  path: "/diagnostics/resolved",
  getParentRoute: () => projectScopedRoute,
  component: () => <SignalsPage showClosed />,
  staticData: {
    title: "Closed issues",
  },
});

// ----------- topics (project-scoped)
const topicsRoute = createRoute({
  path: "/topics",
  getParentRoute: () => projectScopedRoute,
  component: TopicsPage,
  staticData: {
    title: "Topics",
  },
});

// ----------- dashboards (project-scoped)
const projectDashboardsRoute = createRoute({
  path: "/dashboards",
  getParentRoute: () => projectScopedRoute,
  component: DashboardsPageGuard,
  staticData: {
    title: "Dashboards",
    sidebar: projectDashboardsSidebar,
  },
});

const projectDashboardsIndexRoute = createRoute({
  path: "/",
  getParentRoute: () => projectDashboardsRoute,
  component: ProjectDashboardsPage,
  beforeLoad: redirectLegacyDashboardLink,
});

const projectDashboardDetailRoute = createRoute({
  path: "/$dashboardId",
  getParentRoute: () => projectDashboardsRoute,
  component: ProjectDashboardPage,
  beforeLoad: redirectOldTemplateLink,
  staticData: {
    param: "dashboardId",
  },
});

// ----------- traces redirect (old path → /logs, handles ?tab= params)
const tracesRedirectRoute = createRoute({
  path: "/traces",
  getParentRoute: () => projectScopedRoute,
  component: TracesTabRedirect,
});

// ----------- experiments (project-scoped)
const experimentsRoute = createRoute({
  path: "/experiments",
  getParentRoute: () => projectScopedRoute,
  component: ExperimentsPageGuard,
  staticData: {
    title: "Experiments",
  },
});

const experimentsListRoute = createRoute({
  path: "/",
  getParentRoute: () => experimentsRoute,
  component: ExperimentsPage,
});

const compareExperimentsRoute = createRoute({
  path: "/$datasetId/compare",
  getParentRoute: () => experimentsRoute,
  component: CompareExperimentsPage,
  pendingComponent: Loader,
  staticData: {
    param: "compare",
    paramValue: "Compare",
  },
});

// ----------- datasets (project-scoped)
const datasetsRoute = createRoute({
  path: "/datasets",
  getParentRoute: () => projectScopedRoute,
  component: DatasetsPageGuard,
  staticData: {
    title: "Datasets",
  },
});

const datasetsListRoute = createRoute({
  path: "/",
  getParentRoute: () => datasetsRoute,
  component: DatasetsPage,
});

const datasetDetailRoute = createRoute({
  path: "/$datasetId",
  getParentRoute: () => datasetsRoute,
  component: DatasetDetailPage,
  staticData: {
    param: "datasetId",
  },
});

const datasetItemsRoute = createRoute({
  path: "/items",
  getParentRoute: () => datasetDetailRoute,
  component: DatasetItemsPage,
});

// ----------- test suites (project-scoped)
const testSuitesRoute = createRoute({
  path: "/test-suites",
  getParentRoute: () => projectScopedRoute,
  component: DatasetsPageGuard,
  staticData: {
    title: "Test suites",
  },
});

const testSuitesListRoute = createRoute({
  path: "/",
  getParentRoute: () => testSuitesRoute,
  component: TestSuitesPage,
});

const testSuiteRoute = createRoute({
  path: "/$suiteId",
  getParentRoute: () => testSuitesRoute,
  component: DatasetDetailPage,
  staticData: {
    param: "suiteId",
  },
});

const testSuiteItemsRoute = createRoute({
  path: "/items",
  getParentRoute: () => testSuiteRoute,
  component: TestSuiteItemsPage,
});

// ----------- prompts (project-scoped)
const promptsRoute = createRoute({
  path: "/prompts",
  getParentRoute: () => projectScopedRoute,
  staticData: {
    title: "Prompt library",
  },
  component: PromptsPageGuard,
});

const promptsListRoute = createRoute({
  path: "/",
  getParentRoute: () => promptsRoute,
  component: PromptsPage,
});

const promptRoute = createRoute({
  path: "/$promptId",
  getParentRoute: () => promptsRoute,
  component: PromptPage,
  staticData: {
    param: "promptId",
  },
});

// ----------- playground (project-scoped)
const playgroundRoute = createRoute({
  path: "/playground",
  getParentRoute: () => projectScopedRoute,
  staticData: {
    title: "Playground",
  },
  component: PlaygroundPageGuard,
});

const playgroundIndexRoute = createRoute({
  path: "/",
  getParentRoute: () => playgroundRoute,
  component: PlaygroundPage,
  pendingComponent: Loader,
});

// ----------- optimizations (project-scoped)
const optimizationsRoute = createRoute({
  path: "/optimizations",
  getParentRoute: () => projectScopedRoute,
  component: OptimizationsPageGuard,
  staticData: {
    title: "Optimization runs",
  },
});

const optimizationsListRoute = createRoute({
  path: "/",
  getParentRoute: () => optimizationsRoute,
  component: OptimizationsPage,
});

const optimizationCompareRedirectRoute = createRoute({
  path: "/$datasetId/compare",
  getParentRoute: () => optimizationsRoute,
  component: OptimizationCompareRedirect,
});

// Back-compat: the new-run flow moved from `/optimizations/new` into a sidebar
// (`/optimizations?new=true`). Keep the legacy path working — a static `/new`
// also wins over the `/$optimizationId` detail route.
const optimizationsNewRedirectRoute = createRoute({
  path: "/new",
  getParentRoute: () => optimizationsRoute,
  component: OptimizationsNewRedirect,
});

const optimizationBaseRoute = createRoute({
  path: "/$optimizationId",
  getParentRoute: () => optimizationsRoute,
  staticData: {
    param: "optimizationId",
  },
});

const optimizationRoute = createRoute({
  path: "/",
  getParentRoute: () => optimizationBaseRoute,
  component: OptimizationPage,
});

// The trial view lives in a sidebar on the run overview; old /trials deep
// links redirect there with their params intact.
const trialRoute = createRoute({
  path: "/trials",
  getParentRoute: () => optimizationBaseRoute,
  component: TrialsRedirect,
});

// ----------- agent runner (project-scoped)
const agentRunnerRoute = createRoute({
  path: "/agent-playground",
  getParentRoute: () => projectScopedRoute,
  staticData: {
    title: "Agent playground",
  },
  component: AgentPlaygroundPageGuard,
});

// ----------- online evaluation (project-scoped)
const onlineEvaluationRoute = createRoute({
  path: "/online-evaluation",
  getParentRoute: () => projectScopedRoute,
  staticData: {
    title: "Online evaluation",
  },
  component: OnlineEvaluationPageGuard,
});

const onlineEvaluationListRoute = createRoute({
  path: "/",
  getParentRoute: () => onlineEvaluationRoute,
  component: OnlineEvaluationPage,
});

const onlineEvaluationRuleRoute = createRoute({
  path: "/$ruleId",
  getParentRoute: () => onlineEvaluationRoute,
  component: OnlineEvaluationRulePage,
  staticData: {
    param: "ruleId",
  },
});

// ----------- annotation queues (project-scoped)
const annotationQueuesRoute = createRoute({
  path: "/annotation-queues",
  getParentRoute: () => projectScopedRoute,
  staticData: {
    title: "Annotation queues",
  },
});

const annotationQueuesListRoute = createRoute({
  path: "/",
  getParentRoute: () => annotationQueuesRoute,
  component: AnnotationQueuesPage,
});

const annotationQueueDetailsRoute = createRoute({
  path: "/$annotationQueueId",
  getParentRoute: () => annotationQueuesRoute,
  component: AnnotationQueuePage,
  staticData: {
    param: "annotationQueueId",
  },
});

// ----------- alerts (project-scoped)
const alertsRoute = createRoute({
  path: "/alerts",
  getParentRoute: () => projectScopedRoute,
  staticData: {
    title: "Alerts",
  },
  component: AlertsPageGuard,
});

const alertNewRoute = createRoute({
  path: "/new",
  getParentRoute: () => alertsRoute,
  staticData: {
    title: "New alert",
  },
  component: AlertEditPageGuard,
});

const alertEditRoute = createRoute({
  path: "/$alertId",
  getParentRoute: () => alertsRoute,
  staticData: {
    param: "alertId",
  },
  component: AlertEditPageGuard,
});

// ═══════════════════════════════════════════════════════════════
// WORKSPACE-LEVEL ROUTES (stay at workspace level)
// ═══════════════════════════════════════════════════════════════

// ----------- dashboards (workspace-level)
const dashboardsRoute = createRoute({
  path: "/dashboards",
  getParentRoute: () => workspaceRoute,
  component: DashboardsPageGuard,
  staticData: {
    title: "Dashboards",
    sidebar: workspaceDashboardsSidebar,
  },
});

const dashboardsPageRoute = createRoute({
  path: "/",
  getParentRoute: () => dashboardsRoute,
  component: DashboardsPage,
});

const dashboardDetailRoute = createRoute({
  path: "/$dashboardId",
  getParentRoute: () => dashboardsRoute,
  component: DashboardPage,
  staticData: {
    param: "dashboardId",
  },
});

// ----------- guardrails (workspace-level)
const guardrailsRoute = createRoute({
  path: "/guardrails",
  getParentRoute: () => workspaceRoute,
  component: GuardrailsPageGuard,
  staticData: {
    title: "Guardrails",
  },
});

const guardrailsPageRoute = createRoute({
  path: "/",
  getParentRoute: () => guardrailsRoute,
  component: GuardrailsPage,
});

// ----------- configuration (workspace-level)
const configurationRoute = createRoute({
  path: "/configuration",
  getParentRoute: () => workspaceRoute,
  staticData: {
    title: "Configuration",
  },
  component: ConfigurationPage,
});

// ═══════════════════════════════════════════════════════════════
// SDK REDIRECT ROUTES
// ═══════════════════════════════════════════════════════════════

const redirectRoute = createRoute({
  path: "/redirect",
  getParentRoute: () => workspaceRoute,
});

const homeRedirectRoute = createRoute({
  path: "/",
  getParentRoute: () => redirectRoute,
  component: () => <Navigate to="/" />,
});

const redirectProjectsRoute = createRoute({
  path: "/projects",
  getParentRoute: () => redirectRoute,
  component: RedirectProjects,
});

const redirectDatasetsRoute = createRoute({
  path: "/datasets",
  getParentRoute: () => redirectRoute,
  component: RedirectDatasets,
});

// ----------- SME flow
const homeSMERoute = createRoute({
  path: "/$workspaceName/sme",
  getParentRoute: () => workspaceGuardSMELayoutRoute,
  component: lazy(() => import("@/v2/pages/SMEFlowPage/SMEFlowPage")),
  pendingComponent: Loader,
});

// ----------- Automation logs
const automationLogsRoute = createRoute({
  path: "/$workspaceName/automation-logs",
  getParentRoute: () => workspaceGuardEmptyLayoutRoute,
  component: AutomationLogsPage,
});

// ═══════════════════════════════════════════════════════════════
// V1 COMPAT REDIRECTS
// ═══════════════════════════════════════════════════════════════

const v1RedirectRoutes = createV1RedirectRoutes(workspaceRoute);

const pluginWorkspaceGuardRoutes = usePluginsStore
  .getState()
  .collectRoutes({ workspaceGuard: workspaceGuardRoute });

// ═══════════════════════════════════════════════════════════════
// ROUTE TREE
// ═══════════════════════════════════════════════════════════════

const routeTree = rootRoute.addChildren([
  pairingRoute,
  pairingRouteOssAlias,
  oauthConsentRoute,
  workspaceGuardEmptyLayoutRoute.addChildren([automationLogsRoute]),
  workspaceGuardPartialLayoutRoute.addChildren([
    quickstartRoute,
    getStartedRoute,
  ]),
  workspaceGuardSMELayoutRoute.addChildren([homeSMERoute]),
  workspaceGuardRoute.addChildren([
    baseRoute,
    homeRoute,
    workspaceRoute.addChildren([
      workspaceIndexRoute,
      // Projects: workspace-level list + project-scoped routes
      projectsRoute.addChildren([
        projectsListRoute,
        projectScopedRoute.addChildren([
          projectHomeRoute,
          ollieRoute,
          logsRoute,
          diagnosticsRoute,
          diagnosticsResolvedRoute,
          topicsRoute,
          projectDashboardsRoute.addChildren([
            projectDashboardsIndexRoute,
            projectDashboardDetailRoute,
          ]),
          tracesRedirectRoute,
          experimentsRoute.addChildren([
            experimentsListRoute,
            compareExperimentsRoute,
          ]),
          datasetsRoute.addChildren([
            datasetsListRoute,
            datasetDetailRoute.addChildren([datasetItemsRoute]),
          ]),
          testSuitesRoute.addChildren([
            testSuitesListRoute,
            testSuiteRoute.addChildren([testSuiteItemsRoute]),
          ]),
          promptsRoute.addChildren([promptsListRoute, promptRoute]),
          playgroundRoute.addChildren([playgroundIndexRoute]),
          optimizationsRoute.addChildren([
            optimizationsListRoute,
            optimizationsNewRedirectRoute,
            optimizationCompareRedirectRoute,
            optimizationBaseRoute.addChildren([optimizationRoute, trialRoute]),
          ]),
          agentRunnerRoute,
          onlineEvaluationRoute.addChildren([
            onlineEvaluationListRoute,
            onlineEvaluationRuleRoute,
          ]),
          annotationQueuesRoute.addChildren([
            annotationQueuesListRoute,
            annotationQueueDetailsRoute,
          ]),
          alertsRoute.addChildren([alertNewRoute, alertEditRoute]),
        ]),
      ]),

      // Workspace-level routes
      dashboardsRoute.addChildren([dashboardsPageRoute, dashboardDetailRoute]),
      guardrailsRoute.addChildren([guardrailsPageRoute]),
      configurationRoute,

      // SDK redirects
      redirectRoute.addChildren([
        homeRedirectRoute,
        redirectProjectsRoute,
        redirectDatasetsRoute,
      ]),

      // V1 compat redirects (workspace-level → project-scoped)
      ...v1RedirectRoutes,
      ...pluginWorkspaceGuardRoutes,
    ]),
  ]),
]);

installBrowserBackGuard();

export const router = createRouter({
  basepath: import.meta.env.VITE_BASE_URL || "/",
  routeTree,
  // The router keeps a pending screen for 500 ms by default, even when the page is ready.
  defaultPendingMinMs: 0,
  defaultErrorComponent: RouteErrorFallback,
  defaultOnCatch: (error, errorInfo) => {
    // chunk-load-recovery reports chunk errors itself
    if (useChunkReloadStore.getState().reloadPending) return;
    Sentry.captureException(error, {
      contexts: { react: { componentStack: errorInfo.componentStack } },
    });
  },
});

// PostHog and Sentry start after the router, too late to see its page changes, so the router reports them.
let reportedPage = new URL(window.location.href);
router.history.subscribe(() =>
  // The router updates the address in a microtask of its own, queued just before this one.
  queueMicrotask(() => {
    const previous = reportedPage;
    const page = new URL(window.location.href);
    reportedPage = page;

    // Without the hash, which can hold a pairing secret
    const from = previous.pathname + previous.search;
    const to = page.pathname + page.search;
    if (from !== to) {
      Sentry.addBreadcrumb({ category: "navigation", data: { from, to } });
    }
    if (previous.pathname !== page.pathname && posthog.__loaded) {
      posthog.capture("$pageview");
    }
  }),
);

export type AppRouter = typeof router;
