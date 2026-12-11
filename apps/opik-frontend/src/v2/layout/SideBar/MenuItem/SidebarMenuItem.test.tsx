import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ChartLine } from "lucide-react";
import useAppStore from "@/store/AppStore";
import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import { RouteSidebar, RouteSidebarDialogProps } from "@/types/sidebar";
import SidebarMenuItem, { MENU_ITEM_TYPE } from "./SidebarMenuItem";

const mocks = vi.hoisted(() => ({
  routesById: {} as Record<
    string,
    { fullPath: string; options: { staticData?: { sidebar?: RouteSidebar } } }
  >,
}));

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => (
    <a href="#">{children}</a>
  ),
  useRouter: () => ({ routesById: mocks.routesById }),
}));
vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => true,
}));
vi.mock("@/shared/TooltipWrapper/TooltipWrapper", () => ({
  default: ({ children }: { children: React.ReactNode }) => children,
}));
vi.mock("./PinnedMenuSubItems", () => ({
  default: ({ projectId }: { projectId?: string }) => (
    <div>pinned for {projectId ?? "workspace"}</div>
  ),
}));

const Dialog = ({ open, projectId }: RouteSidebarDialogProps) =>
  open ? <div>dialog for {projectId ?? "workspace"}</div> : null;

const sidebar: RouteSidebar = {
  action: { label: "Create thing", permission: "canCreateDashboards", Dialog },
  pinned: {
    entityType: "things",
    useItems: vi.fn(() => []),
    getLink: (id) => ({ path: `/${id}` }),
  },
};

const PROJECT_PATH = "/$workspaceName/projects/$projectId/things";
const WORKSPACE_PATH = "/$workspaceName/things";

const declare = (path: string) => {
  mocks.routesById = {
    index: { fullPath: `${path}/`, options: {} },
    parent: { fullPath: path, options: { staticData: { sidebar } } },
  };
};

const renderItem = (
  path: string,
  { expanded = true, canCreateDashboards = true } = {},
) =>
  render(
    <PermissionsProvider
      value={{
        ...DEFAULT_PERMISSIONS,
        permissions: {
          ...DEFAULT_PERMISSIONS.permissions,
          canCreateDashboards,
        },
      }}
    >
      <SidebarMenuItem
        expanded={expanded}
        item={{
          id: "things",
          path,
          type: MENU_ITEM_TYPE.router,
          icon: ChartLine,
          label: "Things",
        }}
      />
    </PermissionsProvider>,
  );

describe("SidebarMenuItem", () => {
  beforeEach(() => {
    mocks.routesById = {};
    useAppStore.setState({ activeWorkspaceName: "ws", activeProjectId: "p1" });
  });

  it("shows the pins and opens the action dialog its route declares, scoped to the project", () => {
    declare(PROJECT_PATH);
    renderItem(PROJECT_PATH);

    expect(screen.getByText("pinned for p1")).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText("Create thing"));
    expect(screen.getByText("dialog for p1")).toBeInTheDocument();
  });

  it("scopes a workspace route to the workspace", () => {
    declare(WORKSPACE_PATH);
    renderItem(WORKSPACE_PATH);

    expect(screen.getByText("pinned for workspace")).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText("Create thing"));
    expect(screen.getByText("dialog for workspace")).toBeInTheDocument();
  });

  it("hides the action without its permission", () => {
    declare(WORKSPACE_PATH);
    renderItem(WORKSPACE_PATH, { canCreateDashboards: false });

    expect(screen.queryByLabelText("Create thing")).toBeNull();
  });

  it("loads the pinned items while collapsed, before the menu opens", () => {
    declare(PROJECT_PATH);
    vi.mocked(sidebar.pinned!.useItems).mockClear();

    renderItem(PROJECT_PATH, { expanded: false });

    expect(sidebar.pinned!.useItems).toHaveBeenCalled();
  });

  it("opens a menu with the pins and the action on hover when collapsed", () => {
    declare(PROJECT_PATH);
    renderItem(PROJECT_PATH, { expanded: false });

    expect(screen.queryByText("pinned for p1")).toBeNull();
    fireEvent.mouseEnter(screen.getByRole("listitem"));
    expect(screen.getByText("pinned for p1")).toBeInTheDocument();

    fireEvent.click(screen.getByLabelText("Create thing"));
    expect(screen.getByText("dialog for p1")).toBeInTheDocument();
    expect(screen.queryByText("pinned for p1")).toBeNull();
  });

  it("keeps the icon a link to the page when collapsed", () => {
    declare(PROJECT_PATH);
    renderItem(PROJECT_PATH, { expanded: false });

    expect(screen.getByRole("link")).toBeInTheDocument();
  });

  it("renders a plain item when its route declares nothing", () => {
    renderItem("/$workspaceName/other");

    expect(screen.getByText("Things")).toBeInTheDocument();
    expect(screen.queryByRole("button")).toBeNull();
    expect(screen.queryByText(/pinned for/)).toBeNull();
  });
});
