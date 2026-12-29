import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import OpikCostCenterLink from "@/plugins/comet/OpikCostCenterLink";
import CostCenterLink from "./CostCenterLink";

const { plugin, organization } = vi.hoisted(() => ({
  plugin: {
    CollaboratorsTab: null as unknown,
    OpikCostCenterLink: null as unknown,
  },
  organization: { role: "" },
}));

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/analytics/tracking")>()),
  trackEvent: vi.fn(),
}));

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (state: Record<string, unknown>) => unknown) =>
    selector({
      CollaboratorsTab: plugin.CollaboratorsTab,
      OpikCostCenterLink: plugin.OpikCostCenterLink,
    }),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveWorkspaceName: () => "my-workspace",
}));

vi.mock("@/plugins/comet/useUser", () => ({
  default: () => ({ data: { loggedIn: true } }),
}));

vi.mock("@/plugins/comet/useAllWorkspaces", () => ({
  default: () => ({
    data: [{ workspaceName: "my-workspace", organizationId: "org-1" }],
  }),
}));

vi.mock("@/plugins/comet/useOrganizations", () => ({
  default: () => ({
    data: [{ id: "org-1", role: organization.role }],
  }),
}));

vi.mock("@tanstack/react-router", () => ({
  Link: ({
    children,
    ...props
  }: React.AnchorHTMLAttributes<HTMLAnchorElement>) => (
    <a {...props} href="/my-workspace/configuration?tab=cost-center">
      {children}
    </a>
  ),
}));

const LABEL = "Add a price in the Cost center";
const ADMIN_TEXT =
  "An organization admin can add a price in Admin → Organization → Opik cost center.";

const insideComet = (role: ORGANIZATION_ROLE_TYPE) => {
  plugin.CollaboratorsTab = () => null;
  plugin.OpikCostCenterLink = OpikCostCenterLink;
  organization.role = role;
};

// happy-dom follows a clicked link for real and fetches the page, so the test stops it there.
const clickWithoutNavigating = (link: HTMLElement) => {
  link.addEventListener("click", (event) => event.preventDefault());
  fireEvent.click(link);
};

describe("CostCenterLink in the no price note", () => {
  beforeEach(() => {
    plugin.CollaboratorsTab = null;
    plugin.OpikCostCenterLink = null;
  });

  it("links to Opik's Cost center tab outside Comet", () => {
    render(<CostCenterLink action="add a price" />);

    expect(screen.getByRole("link", { name: LABEL }).getAttribute("href")).toBe(
      "/my-workspace/configuration?tab=cost-center",
    );
  });

  it("links an admin inside Comet to EM's model prices page, with the same label", () => {
    insideComet(ORGANIZATION_ROLE_TYPE.admin);

    render(<CostCenterLink action="add a price" />);

    const link = screen.getByRole("link", { name: LABEL });
    expect(link.getAttribute("href")).toContain(
      "organizations/org-1/model-prices",
    );
    expect(link.getAttribute("target")).toBe("_blank");
    expect(screen.queryByText(ADMIN_TEXT)).toBeNull();
  });

  it("names EM's admin page as text for a member inside Comet", () => {
    insideComet(ORGANIZATION_ROLE_TYPE.member);

    render(<CostCenterLink action="add a price" />);

    expect(screen.getByText(ADMIN_TEXT)).toBeTruthy();
    expect(screen.queryByRole("link")).toBeNull();
  });
});

describe("CostCenterLink click tracking", () => {
  beforeEach(() => {
    plugin.CollaboratorsTab = null;
    plugin.OpikCostCenterLink = null;
    vi.mocked(trackEvent).mockClear();
  });

  it.each([
    ["manage prices", "cost_card"],
    ["add a price", "no_price"],
  ] as const)(
    "counts a click on %s in Opik's Cost center",
    (action, source) => {
      render(<CostCenterLink action={action} />);

      clickWithoutNavigating(screen.getByRole("link"));

      expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
        OpikEvent.COST_CENTER_LINK_CLICKED,
        { source, target: "opik" },
      );
    },
  );

  it.each([
    ["manage prices", "cost_card"],
    ["add a price", "no_price"],
  ] as const)(
    "counts an admin's click on %s in EM's model prices page",
    (action, source) => {
      insideComet(ORGANIZATION_ROLE_TYPE.admin);
      render(<CostCenterLink action={action} />);

      clickWithoutNavigating(screen.getByRole("link"));

      expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
        OpikEvent.COST_CENTER_LINK_CLICKED,
        { source, target: "em" },
      );
    },
  );
});
