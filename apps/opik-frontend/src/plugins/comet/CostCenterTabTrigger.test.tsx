import { describe, it, expect, beforeEach, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import CostCenterTabTrigger from "./CostCenterTabTrigger";

const ORG_ID = "org-1";
const WORKSPACE = "my-workspace";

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

// happy-dom follows a clicked link for real and fetches the page, so the test stops it there.
const clickWithoutNavigating = (link: HTMLElement) => {
  link.addEventListener("click", (event) => event.preventDefault());
  fireEvent.click(link);
};

describe("CostCenterTabTrigger", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    hooks.useActiveWorkspaceName.mockReturnValue(WORKSPACE);
    hooks.useUser.mockReturnValue({ data: { loggedIn: true } });
    hooks.useAllWorkspaces.mockReturnValue({
      data: [{ workspaceName: WORKSPACE, organizationId: ORG_ID }],
    });
    givenRole(ORGANIZATION_ROLE_TYPE.admin);
  });

  it("sends an organization admin to EM's cost center in a new tab", () => {
    render(<CostCenterTabTrigger />);

    const link = screen.getByRole("link", { name: /Cost center/ });
    expect(link).toHaveAttribute(
      "href",
      expect.stringContaining(`organizations/${ORG_ID}/model-prices`),
    );
    expect(link).toHaveAttribute(
      "href",
      expect.stringContaining(`from_workspace_name=${WORKSPACE}`),
    );
    expect(link).toHaveAttribute("target", "_blank");
    expect(link).toHaveTextContent("Organization");
  });

  it("tells the caller when an admin follows the link", () => {
    const onClick = vi.fn();
    render(<CostCenterTabTrigger onClick={onClick} />);

    clickWithoutNavigating(screen.getByRole("link", { name: /Cost center/ }));

    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it.each([
    ["a member", ORGANIZATION_ROLE_TYPE.member],
    ["a view-only member", ORGANIZATION_ROLE_TYPE.viewOnly],
    ["an LLM-only user", ORGANIZATION_ROLE_TYPE.opik],
    ["anyone while organizations are still loading", undefined],
  ])("shows nothing for %s", (_label, role) => {
    givenRole(role);

    const { container } = render(<CostCenterTabTrigger />);

    expect(container).toBeEmptyDOMElement();
  });
});
