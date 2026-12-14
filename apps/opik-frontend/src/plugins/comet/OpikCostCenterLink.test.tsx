import { describe, it, expect, beforeEach, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import OpikCostCenterLink from "./OpikCostCenterLink";

const ORG_ID = "org-1";
const WORKSPACE = "my-workspace";
const LABEL = "Manage prices in the Cost center";
const FALLBACK = "An organization admin can manage prices.";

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

const renderLink = (onClick?: () => void) =>
  render(
    <OpikCostCenterLink
      label={LABEL}
      fallback={<p>{FALLBACK}</p>}
      onClick={onClick}
    />,
  );

// happy-dom follows a clicked link for real and fetches the page, so the test stops it there.
const clickWithoutNavigating = (link: HTMLElement) => {
  link.addEventListener("click", (event) => event.preventDefault());
  fireEvent.click(link);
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
    renderLink();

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
    expect(screen.queryByText(FALLBACK)).toBeNull();
  });

  it("tells the caller when an admin follows the link", () => {
    const onClick = vi.fn();
    renderLink(onClick);

    clickWithoutNavigating(screen.getByRole("link", { name: LABEL }));

    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it("reuses the cached user and organizations, so opening a cost card sends no request", () => {
    renderLink();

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
  ])("shows the fallback instead of the link for %s", (_label, role) => {
    givenRole(role);

    renderLink();

    expect(screen.getByText(FALLBACK)).toBeVisible();
    expect(screen.queryByText(LABEL)).toBeNull();
    expect(screen.queryByRole("link")).toBeNull();
  });

  it("shows the fallback while organizations are still loading", () => {
    givenRole(undefined);

    renderLink();

    expect(screen.getByText(FALLBACK)).toBeVisible();
    expect(screen.queryByText(LABEL)).toBeNull();
    expect(screen.queryByRole("link")).toBeNull();
  });

  it("shows the fallback when the workspace has no organization", () => {
    hooks.useAllWorkspaces.mockReturnValue({ data: [] });

    renderLink();

    expect(screen.getByText(FALLBACK)).toBeVisible();
    expect(screen.queryByText(LABEL)).toBeNull();
    expect(screen.queryByRole("link")).toBeNull();
  });
});
