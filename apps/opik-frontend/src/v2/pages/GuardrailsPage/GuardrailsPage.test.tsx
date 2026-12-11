import { render, screen } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { beforeEach, describe, expect, it, vi } from "vitest";

import GuardrailsPage from "./GuardrailsPage";

const mocks = vi.hoisted(() => ({
  fineTuningEnabled: false,
  loaded: true,
}));

vi.mock("@/api/guardrail-policies/useGuardrailsFineTuningEnabled", () => ({
  default: () => ({
    isEnabled: mocks.fineTuningEnabled,
    isLoaded: mocks.loaded,
  }),
}));
vi.mock("@/v2/pages/GuardrailsPage/PoliciesTab/PoliciesTab", () => ({
  default: () => <div data-testid="policies-tab" />,
}));
vi.mock("@/v2/pages/GuardrailsPage/ModelsTab/ModelsTab", () => ({
  default: () => <div data-testid="models-tab" />,
}));

const renderPage = (search = "") => {
  window.history.replaceState({}, "", `/workspace/guardrails${search}`);
  return render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <GuardrailsPage />
    </QueryParamProvider>,
  );
};

describe("GuardrailsPage", () => {
  beforeEach(() => {
    mocks.fineTuningEnabled = false;
    mocks.loaded = true;
  });

  it("keeps a Models tab link in the URL while the toggles have not answered", () => {
    mocks.loaded = false;

    renderPage("?tab=models");

    expect(window.location.search).toBe("?tab=models");
  });

  it("shows the policies alone, with no tabs, while fine-tuning is off", () => {
    renderPage("?tab=models");

    expect(screen.getByTestId("policies-tab")).toBeInTheDocument();
    expect(screen.queryByRole("tab")).not.toBeInTheDocument();
    expect(screen.queryByTestId("models-tab")).not.toBeInTheDocument();
    // The ask for a tab that does not exist is dropped from the URL.
    expect(window.location.search).toBe("");
  });

  it("offers the Models tab while fine-tuning is on, and opens the one the URL names", () => {
    mocks.fineTuningEnabled = true;

    renderPage("?tab=models");

    expect(screen.getByRole("tab", { name: "Policies" })).toBeInTheDocument();
    expect(screen.getByRole("tab", { name: "Models" })).toHaveAttribute(
      "data-state",
      "active",
    );
    expect(screen.getByTestId("models-tab")).toBeInTheDocument();
  });

  it("starts on the policies, and says so in the URL, when no tab is named", () => {
    mocks.fineTuningEnabled = true;

    renderPage();

    expect(screen.getByRole("tab", { name: "Policies" })).toHaveAttribute(
      "data-state",
      "active",
    );
    expect(window.location.search).toBe("?tab=policies");
  });
});
