import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import SidebarMenuSubItems, { MenuSubItem } from "./SidebarMenuSubItems";

const mocks = vi.hoisted(() => ({ activeId: "" }));

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => (
    <a href="#">{children}</a>
  ),
  useMatchRoute:
    () =>
    ({ params }: { params: Record<string, string> }) =>
      params.dashboardId === mocks.activeId ? params : false,
}));

const makeItems = (count: number): MenuSubItem[] =>
  Array.from({ length: count }, (_, index) => ({
    id: `d-${index}`,
    label: `Dashboard ${index}`,
    path: "/$workspaceName/dashboards/$dashboardId",
    params: { workspaceName: "ws", dashboardId: `d-${index}` },
  }));

describe("SidebarMenuSubItems", () => {
  beforeEach(() => {
    mocks.activeId = "";
  });

  it("shows every item when there are three or fewer", () => {
    render(<SidebarMenuSubItems items={makeItems(3)} />);

    expect(screen.getAllByRole("link")).toHaveLength(3);
    expect(screen.queryByText(/Show all/)).toBeNull();
  });

  it("shows three items and expands to all of them, then back", () => {
    render(<SidebarMenuSubItems items={makeItems(5)} />);

    expect(screen.getAllByRole("link")).toHaveLength(3);
    fireEvent.click(screen.getByText("Show all 5"));
    expect(screen.getAllByRole("link")).toHaveLength(5);
    fireEvent.click(screen.getByText("Show less"));
    expect(screen.getAllByRole("link")).toHaveLength(3);
  });

  it("collapses when clicking anywhere else", () => {
    render(
      <>
        <button>elsewhere</button>
        <SidebarMenuSubItems items={makeItems(5)} />
      </>,
    );

    fireEvent.click(screen.getByText("Show all 5"));
    fireEvent.mouseDown(screen.getByText("elsewhere"));

    expect(screen.getAllByRole("link")).toHaveLength(3);
  });

  it("shows every item when not limited", () => {
    render(<SidebarMenuSubItems items={makeItems(5)} limit={false} />);

    expect(screen.getAllByRole("link")).toHaveLength(5);
  });

  it("keeps the open item visible when it is past the first three", () => {
    mocks.activeId = "d-4";
    render(<SidebarMenuSubItems items={makeItems(5)} />);

    expect(screen.getAllByRole("link").map((link) => link.textContent)).toEqual(
      ["Dashboard 0", "Dashboard 1", "Dashboard 2", "Dashboard 4"],
    );
    expect(screen.getByText("Show all 5")).toBeInTheDocument();
  });
});
