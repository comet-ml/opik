import React from "react";
import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import useAppStore from "@/store/AppStore";
import { getPinnedEntitiesKey } from "@/hooks/usePinnedEntities";
import { RouteSidebarPinned } from "@/types/sidebar";
import PinnedMenuSubItems from "./PinnedMenuSubItems";

vi.mock("@tanstack/react-router", () => ({
  useMatchRoute: () => () => false,
  Link: ({
    children,
    to,
    params,
    search,
  }: {
    children: React.ReactNode;
    to: string;
    params: Record<string, string>;
    search?: Record<string, string>;
  }) => (
    <a
      href={`${Object.entries(params).reduce(
        (path, [key, value]) => path.replace(`$${key}`, value),
        to,
      )}${search ? `?${new URLSearchParams(search)}` : ""}`}
    >
      {children}
    </a>
  ),
}));

const NAMES: Record<string, string> = {
  w1: "Workspace one",
  w2: "Workspace two",
  p1: "Project one",
};

const useItems = (ids: string[]) =>
  ids.filter((id) => NAMES[id]).map((id) => ({ id, name: NAMES[id] }));

const workspacePinned: RouteSidebarPinned = {
  entityType: "dashboards",
  useItems,
  getLink: (id) => ({
    path: "/$workspaceName/dashboards/$dashboardId",
    params: { dashboardId: id },
  }),
};

const projectPinned: RouteSidebarPinned = {
  entityType: "dashboards",
  useItems,
  getLink: (id) => ({
    path: "/$workspaceName/projects/$projectId/dashboards",
    search: { dashboardId: id },
  }),
};

describe("PinnedMenuSubItems", () => {
  beforeEach(() => {
    useAppStore.setState({ activeWorkspaceName: "ws" });
    localStorage.clear();
    localStorage.setItem(
      getPinnedEntitiesKey("dashboards", "ws"),
      JSON.stringify(["w2", "w1", "deleted"]),
    );
    localStorage.setItem(
      getPinnedEntitiesKey("dashboards", "ws", "proj"),
      JSON.stringify(["p1"]),
    );
  });

  it("lists the loaded workspace pins in pin order, with their links", () => {
    render(<PinnedMenuSubItems pinned={workspacePinned} />);

    expect(
      screen.getAllByRole("link").map((link) => link.getAttribute("href")),
    ).toEqual(["/ws/dashboards/w2", "/ws/dashboards/w1"]);
  });

  it("lists only the pins of the given project", () => {
    render(<PinnedMenuSubItems pinned={projectPinned} projectId="proj" />);

    expect(screen.getByRole("link", { name: "Project one" })).toHaveAttribute(
      "href",
      "/ws/projects/proj/dashboards?dashboardId=p1",
    );
    expect(screen.getAllByRole("link")).toHaveLength(1);
  });

  it("renders nothing without pins", () => {
    const { container } = render(
      <PinnedMenuSubItems pinned={projectPinned} projectId="empty" />,
    );

    expect(container).toBeEmptyDOMElement();
  });
});
