import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import NoPriceChip from "./NoPriceChip";

const { plugin } = vi.hoisted(() => ({
  plugin: { CollaboratorsTab: null as unknown },
}));

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (state: Record<string, unknown>) => unknown) =>
    selector({ CollaboratorsTab: plugin.CollaboratorsTab }),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveWorkspaceName: () => "my-workspace",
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
    >
      {children}
    </a>
  ),
}));

const unknownModel = { model: "stg-test-unknown-xyz", provider: "acme" };

const hoverChip = async () => {
  fireEvent.pointerEnter(screen.getByTestId("data-viewer-no-price"), {
    pointerType: "mouse",
  });
  await waitFor(() => expect(screen.getByTestId("no-price-note")).toBeTruthy());
};

describe("NoPriceChip", () => {
  beforeEach(() => {
    plugin.CollaboratorsTab = null;
  });

  it("is a button Tab reaches, and focusing it shows the note with the Cost center link", async () => {
    render(<NoPriceChip spans={[unknownModel]} scope="span" />);
    const chip = screen.getByRole("button", { name: "No price" });
    expect(chip.tabIndex).toBe(0);

    fireEvent.focus(chip);

    expect(await screen.findByTestId("no-price-note")).toBeTruthy();
    const link = screen.getByTestId("link");
    expect(link.textContent).toBe("Add a price in the Cost center");
    expect(link.getAttribute("data-to")).toBe("/$workspaceName/configuration");
    expect(JSON.parse(link.getAttribute("data-search")!)).toEqual({
      tab: "cost-center",
    });
  });

  it("points to EM's admin page inside Comet, with no Opik link", async () => {
    plugin.CollaboratorsTab = () => null;
    render(<NoPriceChip spans={[unknownModel]} scope="span" />);

    await hoverChip();

    expect(
      screen.getByText(
        "An organization admin can add a price in Admin → Organization → Opik cost center.",
      ),
    ).toBeTruthy();
    expect(screen.queryByTestId("link")).toBeNull();
  });
});
