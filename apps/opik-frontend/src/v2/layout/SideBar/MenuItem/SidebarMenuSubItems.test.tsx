import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import SidebarMenuSubItems, { MenuSubItem } from "./SidebarMenuSubItems";

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => (
    <a href="#">{children}</a>
  ),
}));

const makeItems = (count: number): MenuSubItem[] =>
  Array.from({ length: count }, (_, index) => ({
    id: `d-${index}`,
    label: `Dashboard ${index}`,
    path: "/$workspaceName/dashboards/$dashboardId",
    params: { workspaceName: "ws", dashboardId: `d-${index}` },
  }));

describe("SidebarMenuSubItems", () => {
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
});
