import { describe, it, expect, beforeEach, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import OpikCostCenterLink from "./OpikCostCenterLink";

const ORG_ID = "org-1";
const WORKSPACE = "my-workspace";
const LABEL = "Opik cost center";

const hooks = vi.hoisted(() => ({
  useActiveWorkspaceName: vi.fn(),
  useUser: vi.fn(),
  useAllWorkspaces: vi.fn(),
  useOrganizations: vi.fn(),
}));

vi.mock("@/store/AppStore", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/store/AppStore")>();
  return { ...actual, useActiveWorkspaceName: hooks.useActiveWorkspaceName };
});
vi.mock("@/plugins/comet/useUser", () => ({ default: hooks.useUser }));
vi.mock("@/plugins/comet/useAllWorkspaces", () => ({
  default: hooks.useAllWorkspaces,
}));
vi.mock("@/plugins/comet/useOrganizations", () => ({
  default: hooks.useOrganizations,
}));

const givenRole = (role?: ORGANIZATION_ROLE_TYPE) => {
  hooks.useOrganizations.mockReturnValue({
    data: role ? [{ id: ORG_ID, role }] : undefined,
  });
};

describe("OpikCostCenterLink", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    hooks.useActiveWorkspaceName.mockReturnValue(WORKSPACE);
    hooks.useUser.mockReturnValue({ data: { loggedIn: true } });
    hooks.useAllWorkspaces.mockReturnValue({
      data: [{ workspaceName: WORKSPACE, organizationId: ORG_ID }],
    });
    givenRole(ORGANIZATION_ROLE_TYPE.admin);
  });

  it("links an organization admin to EM's model prices page in a new tab", () => {
    render(<OpikCostCenterLink label={LABEL} />);

    const link = screen.getByRole("link", { name: LABEL });
    expect(link).toHaveAttribute(
      "href",
      expect.stringContaining(`organizations/${ORG_ID}/model-prices`),
    );
    expect(link).toHaveAttribute(
      "href",
      expect.stringContaining(`from_workspace_name=${WORKSPACE}`),
    );
    expect(link).toHaveAttribute("target", "_blank");
  });

  it("reuses the cached user and organizations, so opening a cost card sends no request", () => {
    render(<OpikCostCenterLink label={LABEL} />);

    expect(hooks.useUser).toHaveBeenCalledWith(
      expect.objectContaining({ staleTime: Infinity }),
    );
    expect(hooks.useOrganizations).toHaveBeenCalledWith(
      expect.objectContaining({ staleTime: Infinity }),
    );
  });

  it.each([
    ["a member", ORGANIZATION_ROLE_TYPE.member],
    ["a view-only member", ORGANIZATION_ROLE_TYPE.viewOnly],
    ["an LLM-only user", ORGANIZATION_ROLE_TYPE.opik],
  ])("shows the label as plain text for %s", (_label, role) => {
    givenRole(role);

    render(<OpikCostCenterLink label={LABEL} />);

    expect(screen.getByText(LABEL)).toBeVisible();
    expect(screen.queryByRole("link")).toBeNull();
  });

  it("shows the label as plain text while organizations are still loading", () => {
    givenRole(undefined);

    render(<OpikCostCenterLink label={LABEL} />);

    expect(screen.getByText(LABEL)).toBeVisible();
    expect(screen.queryByRole("link")).toBeNull();
  });

  it("shows the label as plain text when the workspace has no organization", () => {
    hooks.useAllWorkspaces.mockReturnValue({ data: [] });

    render(<OpikCostCenterLink label={LABEL} />);

    expect(screen.getByText(LABEL)).toBeVisible();
    expect(screen.queryByRole("link")).toBeNull();
  });
});
