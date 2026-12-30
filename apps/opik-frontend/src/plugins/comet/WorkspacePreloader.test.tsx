import { describe, it, expect, beforeEach, afterEach, vi } from "vitest";
import { act, fireEvent, render, screen } from "@testing-library/react";
import type { ReactNode } from "react";
import { ORGANIZATION_ROLE_TYPE, Workspace } from "./types";
import useAppStore from "@/store/AppStore";
import WorkspacePreloader from "./WorkspacePreloader";
import useAnalyticsStore from "./analytics/analyticsStore";
import useSegment from "./analytics/useSegment";

const ORG_ID = "org-1";
const SPEND_WORKSPACE = `__ai_spend_${ORG_ID}__`;

const route = vi.hoisted(() => ({
  workspaceName: undefined as string | undefined,
  pathname: "/",
}));

const hooks = vi.hoisted(() => ({
  useUser: vi.fn(),
  useAllWorkspaces: vi.fn(),
  useOrganizations: vi.fn(),
  usePendingWorkspaceInvites: vi.fn(),
  accept: vi.fn(),
}));

const posthog = vi.hoisted(() => ({ identify: vi.fn() }));

vi.mock("@tanstack/react-router", () => ({
  Navigate: ({ params }: { params: { workspaceName: string } }) =>
    `navigate:${params.workspaceName}`,
  Link: ({ children }: { children: ReactNode }) => children,
  useLocation: () => ({ pathname: route.pathname }),
  useMatchRoute: () => () => route.pathname === "/",
  useParams: ({
    select,
  }: {
    select: (params: Record<string, string | undefined>) => unknown;
  }) => select({ workspaceName: route.workspaceName }),
}));
vi.mock("posthog-js/react", () => ({ usePostHog: () => posthog }));
vi.mock("./analytics/useSegment", () => ({ default: vi.fn() }));
vi.mock("./analytics/reo", () => ({ identifyReoUser: vi.fn() }));
vi.mock("./useUser", () => ({ default: hooks.useUser }));
vi.mock("./useAllWorkspaces", () => ({ default: hooks.useAllWorkspaces }));
vi.mock("./useOrganizations", () => ({ default: hooks.useOrganizations }));
vi.mock("./api/usePendingWorkspaceInvites", () => ({
  default: hooks.usePendingWorkspaceInvites,
  useAcceptWorkspaceInviteMutation: () => ({
    mutate: hooks.accept,
    isPending: false,
  }),
  useDeclineWorkspaceInviteMutation: () => ({
    mutate: vi.fn(),
    isPending: false,
  }),
}));

const workspace = (workspaceName: string, isDefault = false): Workspace => ({
  workspaceId: workspaceName,
  workspaceName,
  organizationId: ORG_ID,
  default: isDefault,
});

const givenWorkspaces = (workspaces: Workspace[]) =>
  hooks.useAllWorkspaces.mockReturnValue({ data: workspaces });

describe("WorkspacePreloader", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    route.workspaceName = undefined;
    route.pathname = "/";
    hooks.useUser.mockReturnValue({
      isLoading: false,
      data: {
        loggedIn: true,
        userName: "admin",
        email: "admin@example.com",
        gitHub: false,
        defaultWorkspace: "admin",
        suspended: false,
      },
    });
    hooks.useOrganizations.mockReturnValue({
      data: [{ id: ORG_ID, role: ORGANIZATION_ROLE_TYPE.admin }],
    });
    hooks.usePendingWorkspaceInvites.mockReturnValue({ data: [] });
  });

  describe("on a workspace the user is not a member of", () => {
    const invite = {
      workspaceCode: "code-1",
      workspaceName: "research",
      invitedBy: "alice",
    };

    beforeEach(() => {
      givenWorkspaces([workspace("team-a", true)]);
      route.workspaceName = "research";
      route.pathname = "/research/projects";
    });

    it("offers to accept a pending invite to it", () => {
      hooks.usePendingWorkspaceInvites.mockReturnValue({ data: [invite] });

      render(<WorkspacePreloader>app</WorkspacePreloader>);

      expect(
        screen.queryByText("This is a private project"),
      ).not.toBeInTheDocument();
      fireEvent.click(screen.getByText("Accept"));
      expect(hooks.accept).toHaveBeenCalledWith(invite);
    });

    it("says the project is private when there is no invite to it", () => {
      hooks.usePendingWorkspaceInvites.mockReturnValue({
        data: [{ ...invite, workspaceName: "another" }],
      });

      render(<WorkspacePreloader>app</WorkspacePreloader>);

      expect(screen.getByText("This is a private project")).toBeInTheDocument();
      expect(screen.queryByText("Accept")).not.toBeInTheDocument();
    });
  });

  // Org admins get the AI Spend workspace in their list, often first.
  it("lands an admin with no default workspace on a regular workspace", () => {
    givenWorkspaces([workspace(SPEND_WORKSPACE), workspace("team-a")]);

    render(<WorkspacePreloader>app</WorkspacePreloader>);

    expect(screen.getByText("navigate:team-a")).toBeInTheDocument();
  });

  it("lands on the default workspace when one is set", () => {
    givenWorkspaces([
      workspace(SPEND_WORKSPACE),
      workspace("team-a"),
      workspace("team-b", true),
    ]);

    render(<WorkspacePreloader>app</WorkspacePreloader>);

    expect(screen.getByText("navigate:team-b")).toBeInTheDocument();
  });

  describe("for a user who must verify their email", () => {
    const originalLocation = window.location;
    const origin = "http://localhost";

    const givenLocation = (search = "") =>
      Object.defineProperty(window, "location", {
        value: { href: "", origin, search },
        writable: true,
      });

    beforeEach(() => {
      window.localStorage.clear();
      hooks.useUser.mockReturnValue({
        isLoading: false,
        data: {
          loggedIn: true,
          emailVerificationRequired: true,
          userName: "new-user",
          email: "new-user@example.com",
          gitHub: false,
          defaultWorkspace: "new-user",
          suspended: false,
        },
      });
      givenWorkspaces([workspace("new-user", true)]);
      // the default workspace's landing page renders the app before workspaces load
      route.workspaceName = "new-user";
      route.pathname = "/new-user/get-started";
    });

    afterEach(() => {
      Object.defineProperty(window, "location", {
        value: originalLocation,
        writable: true,
      });
    });

    it("sends them to Comet's verification page, even from a landing page", () => {
      givenLocation();

      render(<WorkspacePreloader>app</WorkspacePreloader>);

      expect(window.location.href).toContain("email-verification");
      expect(screen.queryByText("app")).not.toBeInTheDocument();
    });

    it("keeps an MCP install to resume after verifying", () => {
      const returnTo = `${origin}/opik/api/v1/oauth/authorize?client_id=mcp`;
      givenLocation(`?returnTo=${encodeURIComponent(returnTo)}`);

      render(<WorkspacePreloader>app</WorkspacePreloader>);

      expect(window.localStorage.getItem("mcpOAuthRedirectURL")).toBe(returnTo);
    });
  });

  it("opens the app for a user with no API keys", () => {
    givenWorkspaces([workspace("team-a", true)]);
    route.workspaceName = "team-a";
    route.pathname = "/team-a/projects";

    render(<WorkspacePreloader>app</WorkspacePreloader>);

    expect(screen.getByText("app")).toBeInTheDocument();
    expect(useAppStore.getState().user).toEqual({
      userName: "admin",
      email: "admin@example.com",
    });
  });

  it("identifies the user once analytics has started, even if the user loaded first", () => {
    useAnalyticsStore.setState({ isReady: false });
    givenWorkspaces([workspace("admin", true)]);
    route.workspaceName = "admin";
    route.pathname = "/admin/projects";

    render(<WorkspacePreloader>app</WorkspacePreloader>);
    expect(posthog.identify).not.toHaveBeenCalled();
    expect(useSegment).toHaveBeenLastCalledWith(undefined);

    act(() => useAnalyticsStore.setState({ isReady: true }));
    expect(posthog.identify).toHaveBeenCalledExactlyOnceWith("admin", {
      email: "admin@example.com",
    });
    expect(useSegment).toHaveBeenLastCalledWith("admin");
  });

  it("still opens the AI Spend pages", () => {
    givenWorkspaces([workspace(SPEND_WORKSPACE), workspace("team-a")]);
    route.workspaceName = SPEND_WORKSPACE;
    route.pathname = `/${SPEND_WORKSPACE}/ai-spend`;

    render(<WorkspacePreloader>ai spend page</WorkspacePreloader>);

    expect(screen.getByText("ai spend page")).toBeInTheDocument();
  });
});
