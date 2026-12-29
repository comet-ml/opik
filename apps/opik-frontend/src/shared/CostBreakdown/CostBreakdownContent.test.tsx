import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { ORGANIZATION_ROLE_TYPE } from "@/plugins/comet/types";
import OpikCostCenterLink from "@/plugins/comet/OpikCostCenterLink";
import CostBreakdownHoverCard from "./CostBreakdownHoverCard";
import { CostBreakdownTarget } from "./types";

const { plugin, organization, navigate } = vi.hoisted(() => ({
  plugin: {
    CollaboratorsTab: null as unknown,
    OpikCostCenterLink: null as unknown,
  },
  organization: { role: "" },
  navigate: vi.fn(),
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
    to,
    params,
    search,
    children,
  }: {
    to: string;
    params: Record<string, string>;
    search: Record<string, string>;
    children: React.ReactNode;
  }) => (
    <a
      data-testid="link"
      data-to={to}
      data-params={JSON.stringify(params)}
      data-search={JSON.stringify(search)}
      onClick={() => navigate({ to, params, search })}
    >
      {children}
    </a>
  ),
}));

vi.mock("./SpanCostBreakdown", () => ({
  default: () => <div>span breakdown</div>,
}));

vi.mock("./TraceCostBreakdown", () => ({
  default: () => <div>trace breakdown</div>,
}));

vi.mock("./ThreadCostBreakdown", () => ({
  default: () => <div>thread breakdown</div>,
}));

const TARGETS: Record<CostBreakdownTarget["kind"], CostBreakdownTarget> = {
  span: {
    kind: "span",
    span: {
      model: "gpt-4.1-mini",
      provider: "openai",
      total_estimated_cost: 0.0000114,
    },
  },
  trace: { kind: "trace", projectId: "p", traceId: "t", cost: 0.42 },
  thread: { kind: "thread", projectId: "p", threadId: "th", cost: 0.42 },
};

const ADMIN_TEXT =
  "An organization admin can manage prices in Admin → Organization → Opik cost center.";
const DOCS_LINK_NAME = "How costs are computed";

const renderCost = (
  target: CostBreakdownTarget = TARGETS.span,
  onRowClick = vi.fn(),
) =>
  render(
    <TooltipProvider>
      <div onClick={onRowClick}>
        <CostBreakdownHoverCard target={target} tooltip="Estimated cost">
          <span>$0.42</span>
        </CostBreakdownHoverCard>
      </div>
    </TooltipProvider>,
  );

const hoverCost = () =>
  fireEvent.pointerEnter(screen.getByText("$0.42"), { pointerType: "mouse" });

describe("CostBreakdownContent Cost center footer", () => {
  beforeEach(() => {
    plugin.CollaboratorsTab = null;
    plugin.OpikCostCenterLink = null;
    organization.role = ORGANIZATION_ROLE_TYPE.admin;
    navigate.mockReset();
  });

  it.each(Object.keys(TARGETS) as CostBreakdownTarget["kind"][])(
    "links the %s breakdown to the Cost center tab",
    async (kind) => {
      renderCost(TARGETS[kind]);

      hoverCost();

      expect(await screen.findByText(`${kind} breakdown`)).toBeTruthy();
      const link = screen.getByTestId("link");
      expect(link.textContent).toBe("Manage prices in the Cost center");
      expect(link.getAttribute("data-to")).toBe(
        "/$workspaceName/configuration",
      );
      expect(JSON.parse(link.getAttribute("data-params")!)).toEqual({
        workspaceName: "my-workspace",
      });
      expect(JSON.parse(link.getAttribute("data-search")!)).toEqual({
        tab: "cost-center",
      });
    },
  );

  it("follows the link without the click reaching the row under the card", async () => {
    const onRowClick = vi.fn();
    renderCost(TARGETS.trace, onRowClick);

    hoverCost();
    fireEvent.click(await screen.findByTestId("link"));

    expect(navigate).toHaveBeenCalledTimes(1);
    expect(onRowClick).not.toHaveBeenCalled();
  });

  it("names EM's admin page as text inside Comet when the plugin has no EM link", async () => {
    plugin.CollaboratorsTab = () => null;
    renderCost();

    hoverCost();

    expect(await screen.findByText(ADMIN_TEXT)).toBeTruthy();
    expect(screen.queryByTestId("link")).toBeNull();
  });

  it("links an admin inside Comet straight to EM's model prices page, with no Opik link", async () => {
    plugin.CollaboratorsTab = () => null;
    plugin.OpikCostCenterLink = OpikCostCenterLink;
    renderCost();

    hoverCost();

    const emLink = await screen.findByRole("link", {
      name: "Manage prices in the Cost center",
    });
    expect(emLink.getAttribute("href")).toContain(
      "organizations/org-1/model-prices",
    );
    expect(emLink.getAttribute("target")).toBe("_blank");
    expect(screen.queryByText(ADMIN_TEXT)).toBeNull();
    expect(screen.queryByTestId("link")).toBeNull();
  });

  it("names EM's admin page as text for a member inside Comet, who can't open it", async () => {
    plugin.CollaboratorsTab = () => null;
    plugin.OpikCostCenterLink = OpikCostCenterLink;
    organization.role = ORGANIZATION_ROLE_TYPE.member;
    renderCost();

    hoverCost();

    expect(await screen.findByText(ADMIN_TEXT)).toBeTruthy();
    expect(screen.getAllByRole("link").map((link) => link.textContent)).toEqual(
      [DOCS_LINK_NAME],
    );
  });

  it("links how a span's cost is computed in the Cost center docs, in a new tab", async () => {
    renderCost();

    hoverCost();

    const docsLink = await screen.findByRole("link", { name: DOCS_LINK_NAME });
    expect(docsLink.getAttribute("href")).toBe(
      "https://www.comet.com/docs/opik/tracing/advanced/cost-center?from=llm#how-costs-are-computed",
    );
    expect(docsLink.getAttribute("target")).toBe("_blank");
  });

  it.each(Object.keys(TARGETS) as CostBreakdownTarget["kind"][])(
    "counts a click on how a %s cost is computed",
    async (kind) => {
      vi.mocked(trackEvent).mockClear();
      renderCost(TARGETS[kind]);

      hoverCost();
      fireEvent.click(
        await screen.findByRole("link", { name: DOCS_LINK_NAME }),
      );

      // The card's own open count can land in the same window.
      const docsClicks = vi
        .mocked(trackEvent)
        .mock.calls.filter(
          ([event]) => event === OpikEvent.COST_BREAKDOWN_DOCS_CLICKED,
        );
      expect(docsClicks).toEqual([
        [OpikEvent.COST_BREAKDOWN_DOCS_CLICKED, { entity_type: kind }],
      ]);
    },
  );
});
