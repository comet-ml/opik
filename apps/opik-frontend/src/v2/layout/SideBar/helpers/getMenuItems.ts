import {
  Bell,
  Blocks,
  Bot,
  ChartLine,
  Database,
  FileTerminal,
  FlaskConical,
  House,
  LayoutDashboard,
  LayoutGrid,
  ListChecks,
  Radar,
  Rows3,
  Settings2,
  ShieldCheck,
  Sparkles,
  UserPen,
  Brain,
  GitBranch,
} from "lucide-react";
import OllieOwl from "@/icons/ollie-owl.svg?react";
import {
  MENU_ITEM_TYPE,
  MenuItemGroup,
} from "@/v2/layout/SideBar/MenuItem/SidebarMenuItem";
import PlaygroundNavBadge from "@/v2/layout/SideBar/MenuItem/PlaygroundNavBadge";
import DiagnosticsNavBadge from "@/v2/layout/SideBar/MenuItem/DiagnosticsNavBadge";
import TopicsNavBadge from "@/v2/layout/SideBar/MenuItem/TopicsNavBadge";
const getMenuItems = ({
  projectId,
  canViewExperiments,
  canViewDatasets,
  canViewDashboards,
  canViewPrompts,
  canUsePlayground,
  canViewAgentPlayground,
  canViewOptimizationRuns,
  canViewOnlineEvaluationRules,
  canViewAlerts,
  showHomePage,
  showOlliePage,
  showDiagnostics,
  showTopics,
}: {
  projectId: string | null;
  canViewExperiments: boolean;
  canViewDatasets: boolean;
  canViewDashboards: boolean;
  canViewPrompts: boolean;
  canUsePlayground: boolean;
  canViewAgentPlayground: boolean;
  canViewOptimizationRuns: boolean;
  canViewOnlineEvaluationRules: boolean;
  canViewAlerts: boolean;
  showHomePage: boolean;
  showOlliePage: boolean;
  showDiagnostics: boolean;
  showTopics: boolean;
}): MenuItemGroup[] => {
  const projectPrefix = projectId
    ? "/$workspaceName/projects/$projectId"
    : null;

  const projectPath = (suffix: string) =>
    projectPrefix ? `${projectPrefix}${suffix}` : undefined;

  return [
    {
      id: "home_group",
      items: [
        ...(showHomePage
          ? [
              {
                id: "home",
                path: projectPath("/home"),
                type: MENU_ITEM_TYPE.router as const,
                icon: House,
                label: "Home",
                disabled: !projectPrefix,
              },
            ]
          : []),
        ...(showOlliePage
          ? [
              {
                id: "ollie",
                path: projectPath("/ollie"),
                type: MENU_ITEM_TYPE.router as const,
                icon: OllieOwl,
                label: "Ollie",
                disabled: !projectPrefix,
              },
            ]
          : []),
      ],
    },
    {
      id: "observability",
      label: "Observability",
      items: [
        {
          id: "logs",
          path: projectPath("/logs"),
          type: MENU_ITEM_TYPE.router,
          icon: Rows3,
          label: "Logs",
          disabled: !projectPrefix,
        },
        ...(showDiagnostics
          ? [
              {
                id: "diagnostics",
                path: projectPath("/diagnostics"),
                type: MENU_ITEM_TYPE.router as const,
                icon: Radar,
                label: "Diagnostics",
                disabled: !projectPrefix,
                badge: DiagnosticsNavBadge,
              },
            ]
          : []),
        ...(showTopics
          ? [
              {
                id: "topics",
                path: projectPath("/topics"),
                type: MENU_ITEM_TYPE.router as const,
                icon: LayoutGrid,
                label: "Topics",
                disabled: !projectPrefix,
                badge: TopicsNavBadge,
              },
            ]
          : []),
        ...(canViewDashboards
          ? [
              {
                id: "dashboards",
                path: projectPath("/dashboards"),
                type: MENU_ITEM_TYPE.router as const,
                icon: ChartLine,
                label: "Dashboards",
                disabled: !projectPrefix,
              },
            ]
          : []),
      ],
    },
    {
      id: "development",
      label: "Development",
      items: [
        ...(canViewPrompts
          ? [
              {
                id: "prompts",
                path: projectPath("/prompts"),
                type: MENU_ITEM_TYPE.router as const,
                icon: FileTerminal,
                label: "Prompt library",
                disabled: !projectPrefix,
              },
            ]
          : []),
        ...(canViewAgentPlayground
          ? [
              {
                id: "agent_runner",
                path: projectPath("/agent-playground"),
                type: MENU_ITEM_TYPE.router as const,
                icon: GitBranch,
                label: "Agent playground",
                disabled: !projectPrefix,
              },
            ]
          : []),
        ...(canUsePlayground
          ? [
              {
                id: "playground",
                path: projectPath("/playground"),
                type: MENU_ITEM_TYPE.router as const,
                icon: Blocks,
                label: "Prompt playground",
                disabled: !projectPrefix,
                badge: PlaygroundNavBadge,
              },
            ]
          : []),
        ...(canViewOptimizationRuns
          ? [
              {
                id: "optimizations",
                path: projectPath("/optimizations"),
                type: MENU_ITEM_TYPE.router as const,
                icon: Sparkles,
                label: "Optimization runs",
                disabled: !projectPrefix,
              },
            ]
          : []),
      ],
    },
    {
      id: "evaluation",
      label: "Evaluation",
      items: [
        ...(canViewDatasets
          ? [
              {
                id: "test_suites",
                path: projectPath("/test-suites"),
                type: MENU_ITEM_TYPE.router as const,
                icon: ListChecks,
                label: "Test suites",
                disabled: !projectPrefix,
              },
              {
                id: "datasets",
                path: projectPath("/datasets"),
                type: MENU_ITEM_TYPE.router as const,
                icon: Database,
                label: "Datasets",
                disabled: !projectPrefix,
              },
            ]
          : []),
        ...(canViewExperiments
          ? [
              {
                id: "experiments",
                path: projectPath("/experiments"),
                type: MENU_ITEM_TYPE.router as const,
                icon: FlaskConical,
                label: "Experiments",
                disabled: !projectPrefix,
              },
            ]
          : []),
        {
          id: "annotation_queues",
          path: projectPath("/annotation-queues"),
          type: MENU_ITEM_TYPE.router,
          icon: UserPen,
          label: "Annotation queues",
          disabled: !projectPrefix,
        },
      ],
    },
    {
      id: "production",
      label: "Production",
      items: [
        ...(canViewOnlineEvaluationRules
          ? [
              {
                id: "online_evaluation",
                path: projectPath("/online-evaluation"),
                type: MENU_ITEM_TYPE.router as const,
                icon: Brain,
                label: "Online evaluation",
                disabled: !projectPrefix,
              },
            ]
          : []),
        ...(canViewAlerts
          ? [
              {
                id: "alerts",
                path: projectPath("/alerts"),
                type: MENU_ITEM_TYPE.router as const,
                icon: Bell,
                label: "Alerts",
                disabled: !projectPrefix,
              },
            ]
          : []),
      ],
    },
  ].filter((group) => group.items.length > 0);
};

export const getWorkspaceMenuItems = (): MenuItemGroup[] => {
  return [
    {
      id: "workspace-nav",
      items: [
        {
          id: "workspace",
          path: "/$workspaceName/projects",
          type: MENU_ITEM_TYPE.router,
          icon: LayoutDashboard,
          label: "Workspace",
          muted: true,
          exact: true,
        },
        {
          id: "configuration",
          path: "/$workspaceName/configuration",
          type: MENU_ITEM_TYPE.router,
          icon: Settings2,
          label: "Configuration",
          muted: true,
        },
      ],
    },
  ];
};

export const getWorkspaceSidebarMenuItems = ({
  canViewDashboards,
  canViewGuardrails,
}: {
  canViewDashboards: boolean;
  canViewGuardrails: boolean;
}): MenuItemGroup[] => {
  return [
    {
      id: "workspace-sidebar",
      items: [
        {
          id: "projects",
          path: "/$workspaceName/projects",
          type: MENU_ITEM_TYPE.router,
          icon: Bot,
          label: "Projects",
        },
        ...(canViewDashboards
          ? [
              {
                id: "dashboards",
                path: "/$workspaceName/dashboards",
                type: MENU_ITEM_TYPE.router as const,
                icon: ChartLine,
                label: "Dashboards",
              },
            ]
          : []),
        ...(canViewGuardrails
          ? [
              {
                id: "guardrails",
                path: "/$workspaceName/guardrails",
                type: MENU_ITEM_TYPE.router as const,
                icon: ShieldCheck,
                label: "Guardrails",
              },
            ]
          : []),
        {
          id: "configuration",
          path: "/$workspaceName/configuration",
          type: MENU_ITEM_TYPE.router,
          icon: Settings2,
          label: "Configuration",
        },
      ],
    },
  ];
};

export default getMenuItems;
