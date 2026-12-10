import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import NoPriceChip from "./NoPriceChip";

const { isEnabled, plugin } = vi.hoisted(() => ({
  isEnabled: vi.fn(),
  plugin: { CollaboratorsTab: null as unknown },
}));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => isEnabled(),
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
    isEnabled.mockReturnValue(true);
    plugin.CollaboratorsTab = null;
  });

  it("shows nothing while model prices are off", () => {
    isEnabled.mockReturnValue(false);
    render(<NoPriceChip spans={[unknownModel]} scope="span" />);
    expect(screen.queryByTestId("data-viewer-no-price")).toBeNull();
  });

  it("shows nothing without unpriced spans", () => {
    render(<NoPriceChip spans={[]} scope="trace" />);
    expect(screen.queryByTestId("data-viewer-no-price")).toBeNull();
  });

  it("explains a span with a provider and links to the Cost center when self-hosted", async () => {
    render(<NoPriceChip spans={[unknownModel]} scope="span" />);
    expect(screen.getByText("No price")).toBeTruthy();

    await hoverChip();

    expect(
      screen.getByText(
        "Opik has no price for stg-test-unknown-xyz on acme, so this span's cost isn't counted.",
      ),
    ).toBeTruthy();
    const link = screen.getByTestId("link");
    expect(link.textContent).toBe("Add a price in the Cost center");
    expect(link.getAttribute("data-to")).toBe("/$workspaceName/configuration");
    expect(JSON.parse(link.getAttribute("data-params")!)).toEqual({
      workspaceName: "my-workspace",
    });
    expect(JSON.parse(link.getAttribute("data-search")!)).toEqual({
      tab: "cost-center",
    });
  });

  it("explains a span without a provider", async () => {
    render(
      <NoPriceChip
        spans={[{ model: "gpt-4o-mini", provider: undefined }]}
        scope="span"
      />,
    );

    await hoverChip();

    expect(
      screen.getByText(
        "This span has no provider, so Opik can't look up a built-in price for gpt-4o-mini.",
      ),
    ).toBeTruthy();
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

  it("counts a trace's unpriced spans and names each model once", async () => {
    render(
      <NoPriceChip
        spans={[
          unknownModel,
          unknownModel,
          { model: "gpt-4o-mini", provider: undefined },
        ]}
        scope="trace"
      />,
    );

    await hoverChip();

    expect(screen.getByText("3 LLM spans have no price:")).toBeTruthy();
    expect(screen.getByText("stg-test-unknown-xyz (acme)")).toBeTruthy();
    expect(screen.getByText("gpt-4o-mini (no provider)")).toBeTruthy();
  });

  it("puts a trace's single unpriced model on one line", async () => {
    render(<NoPriceChip spans={[unknownModel]} scope="trace" />);

    await hoverChip();

    expect(
      screen.getByText("1 LLM span has no price: stg-test-unknown-xyz (acme)."),
    ).toBeTruthy();
  });
});
