import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { MODEL_PRICES_REST_ENDPOINT } from "@/api/api";
import NoPriceNote from "./NoPriceNote";

const { post, plugin } = vi.hoisted(() => ({
  post: vi.fn(),
  plugin: { CollaboratorsTab: null as unknown },
}));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { post } };
});

vi.mock("@/store/PluginsStore", () => ({
  default: (selector: (state: Record<string, unknown>) => unknown) =>
    selector({ CollaboratorsTab: plugin.CollaboratorsTab }),
}));

vi.mock("@/store/AppStore", () => ({
  useActiveWorkspaceName: () => "my-workspace",
}));

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => <a>{children}</a>,
}));

const renderNote = (element: React.ReactElement) =>
  render(
    <QueryClientProvider
      client={
        new QueryClient({ defaultOptions: { queries: { retry: false } } })
      }
    >
      {element}
    </QueryClientProvider>,
  );

const answerRowProviders = (rowProviders?: string[]) =>
  post.mockResolvedValue({
    data: {
      model: "gpt-4o-mini",
      cost: "0",
      cost_source: "none",
      list_version: 7,
      lines: [],
      row_providers: rowProviders,
    },
  });

describe("NoPriceNote for a span with no provider", () => {
  beforeEach(() => {
    post.mockReset();
    plugin.CollaboratorsTab = null;
  });

  it("names the providers of the organization's rows and asks for an Any provider row", async () => {
    answerRowProviders(["azure", "openai"]);
    renderNote(<NoPriceNote spans={[{ model: "gpt-4o-mini" }]} scope="span" />);

    expect(
      await screen.findByText(
        "Your organization's gpt-4o-mini rows are for azure and openai, but only an Any provider row prices spans with no provider.",
      ),
    ).toBeTruthy();
    expect(screen.getByText("Provider: none")).toBeTruthy();
    expect(
      screen.getByText("Add an Any provider row in the Cost center"),
    ).toBeTruthy();
    expect(post).toHaveBeenCalledWith(
      `${MODEL_PRICES_REST_ENDPOINT}/resolve`,
      { model: "gpt-4o-mini" },
      expect.anything(),
    );
  });

  it("names EM's admin page inside Comet", async () => {
    plugin.CollaboratorsTab = () => null;
    answerRowProviders(["openai"]);
    renderNote(
      <NoPriceNote
        spans={[{ model: "gpt-4o-mini", provider: "" }]}
        scope="span"
      />,
    );

    expect(
      await screen.findByText(
        "Your organization's gpt-4o-mini row is for openai, but only an Any provider row prices spans with no provider.",
      ),
    ).toBeTruthy();
    expect(
      screen.getByText(
        "An organization admin can add an Any provider row in Admin → Organization → Opik cost center.",
      ),
    ).toBeTruthy();
  });

  it("keeps the built-in reason when the organization has no row for the model", async () => {
    answerRowProviders(undefined);
    renderNote(<NoPriceNote spans={[{ model: "gpt-4o-mini" }]} scope="span" />);

    expect(
      await screen.findByText(
        "This span has no provider, so Opik can't look up a built-in price for gpt-4o-mini.",
      ),
    ).toBeTruthy();
    expect(screen.getByText("Provider: none")).toBeTruthy();
  });

  it("names the providers in a trace's list of unpriced models", async () => {
    answerRowProviders(["openai"]);
    renderNote(
      <NoPriceNote
        spans={[
          { model: "gpt-4o-mini" },
          { model: "stg-test-unknown-xyz", provider: "acme" },
        ]}
        scope="trace"
        showsCostCenterLink={false}
      />,
    );

    expect(
      await screen.findByText(
        "gpt-4o-mini (no provider: your rows for it are for openai, and only an Any provider row prices spans with no provider)",
      ),
    ).toBeTruthy();
    expect(screen.getByText("stg-test-unknown-xyz (acme)")).toBeTruthy();
    expect(post).toHaveBeenCalledTimes(1);
  });

  it("asks nothing for a span with a provider", () => {
    renderNote(
      <NoPriceNote
        spans={[{ model: "stg-test-unknown-xyz", provider: "acme" }]}
        scope="span"
      />,
    );

    expect(
      screen.getByText(
        "Opik has no price for stg-test-unknown-xyz on acme, so this span's cost isn't counted.",
      ),
    ).toBeTruthy();
    expect(screen.getByText("Add a price in the Cost center")).toBeTruthy();
    expect(post).not.toHaveBeenCalled();
  });
});
