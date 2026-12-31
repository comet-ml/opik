import { describe, it, expect, vi, beforeEach } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { ORGANIZATION_ROLE_TYPE, Organization, Workspace } from "./types";
import useOrganizationWideWorkspaces from "./useOrganizationWideWorkspaces";

const mocks = vi.hoisted(() => ({
  useOrganizations: vi.fn(),
  get: vi.fn(),
}));

vi.mock("./useOrganizations", () => ({ default: mocks.useOrganizations }));
vi.mock("./api", () => ({ default: { get: mocks.get } }));

const organization = (
  id: string,
  role: ORGANIZATION_ROLE_TYPE,
): Organization => ({
  id,
  name: id,
  paymentPlan: "enterprise_organization",
  role,
  onlyAdminsInviteByEmail: false,
  workspaceRolesEnabled: true,
  costIntelligenceEnabled: false,
});

const workspace = (organizationId: string): Workspace => ({
  workspaceId: `${organizationId}-ws`,
  workspaceName: `${organizationId}-ws`,
  organizationId,
  default: false,
});

const givenOrganizations = (organizations: Organization[]) =>
  mocks.useOrganizations.mockReturnValue({ data: organizations });

const renderWorkspaces = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
  return renderHook(() => useOrganizationWideWorkspaces({ enabled: true }), {
    wrapper,
  });
};

const requestedOrganizationIds = () =>
  mocks.get.mock.calls.map(([, config]) => config.params.organizationId);

describe("useOrganizationWideWorkspaces", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.get.mockImplementation(
      (_url: string, { params }: { params: { organizationId: string } }) =>
        Promise.resolve({ data: [workspace(params.organizationId)] }),
    );
  });

  it("lists every workspace of the organizations where the user is admin or auditor", async () => {
    givenOrganizations([
      organization("admin-org", ORGANIZATION_ROLE_TYPE.admin),
      organization("auditor-org", ORGANIZATION_ROLE_TYPE.auditor),
    ]);

    const { result } = renderWorkspaces();

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(requestedOrganizationIds()).toEqual(["admin-org", "auditor-org"]);
    expect(result.current.data).toEqual([
      workspace("admin-org"),
      workspace("auditor-org"),
    ]);
  });

  it.each([
    ORGANIZATION_ROLE_TYPE.member,
    ORGANIZATION_ROLE_TYPE.viewOnly,
    ORGANIZATION_ROLE_TYPE.opik,
    ORGANIZATION_ROLE_TYPE.emAndMPMOnly,
  ])("does not list the organization's workspaces for a %s", async (role) => {
    givenOrganizations([organization("member-org", role)]);

    const { result } = renderWorkspaces();

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(mocks.get).not.toHaveBeenCalled();
    expect(result.current.data).toEqual([]);
  });
});
