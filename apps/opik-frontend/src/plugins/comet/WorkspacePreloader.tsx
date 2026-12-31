import {
  Link,
  Navigate,
  useLocation,
  useMatchRoute,
  useParams,
} from "@tanstack/react-router";
import { MoveLeft } from "lucide-react";
import React, { useEffect } from "react";

import Loader from "@/shared/Loader/Loader";
import { Button } from "@/ui/button";
import { DEFAULT_WORKSPACE_NAME } from "@/constants/user";
import { isLandingRoute } from "@/lib/landingRoutes";
import useAllWorkspaces from "@/plugins/comet/useAllWorkspaces";
import useAppStore, { useSetAppUser } from "@/store/AppStore";
import { usePostHog } from "posthog-js/react";
import Logo from "@/shared/Logo/Logo";
import { identifyReoUser } from "./analytics/reo";
import useAnalyticsStore from "./analytics/analyticsStore";
import useSegment from "./analytics/useSegment";
import { ORGANIZATION_ROLE_TYPE, Organization, Workspace } from "./types";
import { isAiSpendWorkspace, isHiddenSpendWorkspace } from "./lib/aiSpend";
import usePendingWorkspaceInvites from "./api/usePendingWorkspaceInvites";
import { PendingInviteQuestion } from "./PendingInviteAnswer";
import useOrganizations from "./useOrganizations";
import useUser from "./useUser";
import { buildUrl } from "./utils";
import { RecentWorkspacesMap } from "./useRecentWorkspaces";

const RECENT_WORKSPACES_KEY = "workspaces:recentlyVisited";

function getMostRecentWorkspace(
  workspaces: Workspace[],
): Workspace | undefined {
  let visits: RecentWorkspacesMap = {};
  try {
    const raw = localStorage.getItem(RECENT_WORKSPACES_KEY);
    if (raw) visits = JSON.parse(raw);
  } catch {
    // ignore
  }
  return workspaces
    .filter((ws) => visits[ws.workspaceName])
    .sort((a, b) => visits[b.workspaceName] - visits[a.workspaceName])[0];
}

type WorkspacePreloaderProps = {
  children: React.ReactNode;
};

const hasWorkspaceAccess = (
  workspace: Workspace,
  organizations: Organization[],
): boolean => {
  const workspaceOrganization = organizations?.find(
    (organization) => organization.id === workspace.organizationId,
  );

  return workspaceOrganization?.role !== ORGANIZATION_ROLE_TYPE.emAndMPMOnly;
};

const redirectToEM = () => {
  window.location.href = buildUrl("");
};

// Dedicated key (not redirectURLAfterLogin, which the SSO modal overwrites) so the
// MCP OAuth return survives both email and SSO logins. comet-react consumes it post-login.
const MCP_OAUTH_REDIRECT_URL_KEY = "mcpOAuthRedirectURL";

// Persist the MCP OAuth authorize URL (carried as ?returnTo= by opik-backend) before
// bouncing to login, so the user returns there after authenticating.
const persistMcpOAuthReturn = () => {
  const returnTo = new URLSearchParams(window.location.search).get("returnTo");
  if (!returnTo) return;
  try {
    if (new URL(returnTo).origin === window.location.origin) {
      window.localStorage.setItem(MCP_OAUTH_REDIRECT_URL_KEY, returnTo);
    }
  } catch {
    // ignore a malformed returnTo
  }
};

const WorkspacePreloader: React.FunctionComponent<WorkspacePreloaderProps> = ({
  children,
}) => {
  const setAppUser = useSetAppUser();
  const { data: user, isLoading } = useUser();
  // Comet refuses these until the email is verified
  const canLoadWorkspaces = !!user?.loggedIn && !user.emailVerificationRequired;

  const { data: allWorkspaces } = useAllWorkspaces({
    enabled: canLoadWorkspaces,
  });

  const { data: organizations } = useOrganizations({
    enabled: canLoadWorkspaces,
  });

  const { data: pendingInvites = [] } = usePendingWorkspaceInvites({
    enabled: canLoadWorkspaces,
  });

  const matchRoute = useMatchRoute();
  const workspaceNameFromURL = useParams({
    strict: false,
    select: (params) => params["workspaceName"],
  });
  const { pathname } = useLocation();
  const isRootPath = matchRoute({ to: "/" });

  const isAnalyticsReady = useAnalyticsStore((state) => state.isReady);
  useSegment(isAnalyticsReady ? user?.userName : undefined);

  const posthog = usePostHog();
  useEffect(() => {
    if (!user?.loggedIn) {
      return;
    }

    setAppUser({
      userName: user.userName,
      email: user.email,
    });

    if (!isAnalyticsReady) return;

    posthog?.identify(user.userName, {
      email: user.email,
    });

    // Reo.Dev user identification for usage tracking
    // Prefer GitHub handle if available, otherwise use email
    const workspace = allWorkspaces?.find(
      (ws) => ws.workspaceName === workspaceNameFromURL,
    );
    const organization = organizations?.find(
      (org) => org.id === workspace?.organizationId,
    );

    if (user.gitHub) {
      identifyReoUser({
        username: user.userName,
        type: "github",
        other_identities: [
          {
            username: user.email,
            type: "email",
          },
        ],
        company: organization?.name,
      });
    } else {
      identifyReoUser({
        username: user.email,
        type: "email",
        company: organization?.name,
      });
    }
  }, [
    isAnalyticsReady,
    posthog,
    user?.loggedIn,
    user?.userName,
    user?.email,
    user?.gitHub,
    allWorkspaces,
    organizations,
    workspaceNameFromURL,
    setAppUser,
  ]);

  if (isLoading) {
    return <Loader />;
  }

  if (!user || !user.loggedIn) {
    persistMcpOAuthReturn();
    window.location.href =
      workspaceNameFromURL === DEFAULT_WORKSPACE_NAME || !workspaceNameFromURL
        ? buildUrl("login")
        : buildUrl("login", workspaceNameFromURL);
    return null;
  }

  // Comet refuses everything but sign-in until the email is verified; its own page takes over
  if (user.emailVerificationRequired) {
    persistMcpOAuthReturn();
    window.location.href = buildUrl("email-verification");
    return null;
  }

  if (
    isLandingRoute(pathname) &&
    workspaceNameFromURL &&
    user.defaultWorkspace === workspaceNameFromURL &&
    !user.suspended
  ) {
    useAppStore.getState().setActiveWorkspaceName(workspaceNameFromURL);
    return children;
  }

  if (!allWorkspaces) {
    return <Loader />;
  }

  const matchedWorkspace = workspaceNameFromURL
    ? allWorkspaces.find((ws) => ws.workspaceName === workspaceNameFromURL)
    : null;

  // Hidden spend workspace resolves as "not found" → private-project message.
  const workspace = isHiddenSpendWorkspace(matchedWorkspace, pathname)
    ? null
    : matchedWorkspace;

  if (workspace) {
    if (organizations && !hasWorkspaceAccess(workspace, organizations)) {
      redirectToEM();
      return null;
    }

    useAppStore.getState().setActiveWorkspaceName(workspace.workspaceName);
  } else {
    // Org admins see the AI Spend workspace in the list; it is never a landing target.
    const landingWorkspaces = allWorkspaces.filter(
      (workspace) => !isAiSpendWorkspace(workspace),
    );
    const defaultWorkspace =
      getMostRecentWorkspace(landingWorkspaces) ??
      landingWorkspaces.find((workspace) => workspace.default) ??
      landingWorkspaces[0];

    if (defaultWorkspace) {
      if (
        organizations &&
        !hasWorkspaceAccess(defaultWorkspace, organizations)
      ) {
        redirectToEM();
        return null;
      }

      // an invite to the workspace in the URL can be answered right here: this screen has no user menu
      const inviteForUrl = pendingInvites.find(
        (invite) => invite.workspaceName === workspaceNameFromURL,
      );

      if (isRootPath) {
        useAppStore
          .getState()
          .setActiveWorkspaceName(defaultWorkspace.workspaceName);

        return (
          <Navigate
            to="/$workspaceName"
            params={{ workspaceName: defaultWorkspace.workspaceName }}
          />
        );
      }

      return (
        <main>
          <nav className="comet-header-height flex w-full items-center justify-between gap-6 border-b">
            <Link
              to="/$workspaceName"
              className="absolute left-[18px] z-10 block"
              params={{ workspaceName: defaultWorkspace.workspaceName }}
            >
              <Logo expanded />
            </Link>
          </nav>

          <div className="flex flex-col items-center gap-4 px-10 py-24">
            {inviteForUrl ? (
              <PendingInviteQuestion invite={inviteForUrl} />
            ) : (
              <div className="comet-title-m text-muted-slate">
                This is a private project
              </div>
            )}
            <Link
              to="/$workspaceName"
              params={{ workspaceName: defaultWorkspace.workspaceName }}
            >
              <div className="comet-body flex flex-row items-center justify-end text-[hsl(var(--primary))]">
                <MoveLeft className="mr-2 size-4" /> Go back to your workspace
              </div>
            </Link>
          </div>
        </main>
      );
    }

    window.location.href = buildUrl("login");
    return null;
  }

  if (user.orgReachedTraceLimit) {
    return (
      <div className="flex h-screen w-screen flex-col items-center justify-center gap-4">
        <div className="comet-body py-4">
          Opik traces limit has reached, to continue please purchase additional
          traces via AWS
        </div>

        <Button variant="secondary" onClick={() => window.location.reload()}>
          Refresh page
        </Button>
      </div>
    );
  }

  return children;
};

export default WorkspacePreloader;
