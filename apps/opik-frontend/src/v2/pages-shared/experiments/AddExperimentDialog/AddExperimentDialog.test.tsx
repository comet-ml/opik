import React from "react";
import { describe, it, expect, vi, beforeEach } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import AddExperimentDialog from "./AddExperimentDialog";

vi.mock("@/store/AppStore", () => ({
  default: (selector: (state: { activeWorkspaceName: string }) => string) =>
    selector({ activeWorkspaceName: "test-workspace" }),
}));

const mockRetry = vi.fn();
let mockKeyState = {
  apiKey: "test-api-key",
  isLoading: false,
  isError: false,
  retry: mockRetry,
};
const mockUseUserApiKeyState = vi.fn((options?: { enabled?: boolean }) =>
  options?.enabled === false
    ? { ...mockKeyState, apiKey: "", isLoading: false, isError: false }
    : mockKeyState,
);
vi.mock("@/api/auth/useUserApiKey", () => ({
  useUserApiKeyState: (options?: { enabled?: boolean }) =>
    mockUseUserApiKeyState(options),
}));

vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: { canCreateExperiments: true } }),
}));

let mockIsPhone = false;

vi.mock("@/hooks/useIsPhone", () => ({
  useIsPhone: () => ({ isPhonePortrait: mockIsPhone }),
}));

vi.mock("@/api/projects/useProjectById", () => ({
  default: () => ({ data: undefined }),
}));

vi.mock("@/api/datasets/useProjectDatasetsList", () => ({
  default: () => ({ data: { content: [], total: 0 }, isLoading: false }),
}));

vi.mock("@/shared/SideDialog/SideDialog", () => ({
  default: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));

vi.mock("@/shared/CodeHighlighter/CodeHighlighter", () => ({
  default: ({ data }: { data: string }) => (
    <pre data-testid="experiment-code">{data}</pre>
  ),
}));

vi.mock("@/shared/CodeBlockWithHeader/CodeBlockWithHeader", () => ({
  default: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));

// Only the mobile evaluator picker is multiselect; it reports values in the
// order the user picked them, here out of display order.
vi.mock("@/v2/components/LoadableSelectBox/LoadableSelectBox", () => ({
  default: ({
    multiselect,
    onChange,
  }: {
    multiselect?: boolean;
    onChange: (values: string[]) => void;
  }) =>
    multiselect ? (
      <button
        data-testid="mobile-evaluators"
        onClick={() => onChange(["context_recall", "levenshtein", "equals"])}
      />
    ) : null,
}));

vi.mock("@/shared/InstallOpikSection/InstallOpikSection", () => ({
  default: ({ command }: { command?: string }) => (
    <pre data-testid="install-command">{command}</pre>
  ),
}));

vi.mock("@/v2/pages-shared/onboarding/ApiKeyCard/ApiKeyCard", () => ({
  default: () => null,
}));

vi.mock("@/v2/pages-shared/onboarding/GoogleColabCard/GoogleColabCard", () => ({
  default: () => null,
}));

vi.mock("@/shared/ExplainerDescription/ExplainerDescription", () => ({
  default: () => null,
}));

const toggleEvaluator = (label: string) => {
  const checkbox = screen
    .getByText(label, { selector: "div" })
    .closest("label")
    ?.querySelector("button");
  fireEvent.click(checkbox!);
};

const getCode = () => screen.getByTestId("experiment-code").textContent ?? "";

const getInstallCommand = () =>
  screen.getByTestId("install-command").textContent ?? "";

const renderDialog = () =>
  render(<AddExperimentDialog open setOpen={vi.fn()} projectId="project-1" />);

describe("AddExperimentDialog", () => {
  beforeEach(() => {
    mockIsPhone = false;
    mockRetry.mockClear();
    mockKeyState = {
      apiKey: "test-api-key",
      isLoading: false,
      isError: false,
      retry: mockRetry,
    };
  });

  it("loads the API key only while it is open", () => {
    const { rerender } = render(
      <AddExperimentDialog
        open={false}
        setOpen={vi.fn()}
        projectId="project-1"
      />,
    );
    expect(mockUseUserApiKeyState).toHaveBeenLastCalledWith({ enabled: false });

    rerender(
      <AddExperimentDialog open setOpen={vi.fn()} projectId="project-1" />,
    );
    expect(mockUseUserApiKeyState).toHaveBeenLastCalledWith({ enabled: true });
  });

  it("holds the experiment code back while the API key loads", () => {
    mockKeyState = { ...mockKeyState, apiKey: "", isLoading: true };
    renderDialog();

    expect(screen.queryByTestId("experiment-code")).not.toBeInTheDocument();
  });

  it("says the API key couldn't load and retries on request", () => {
    mockKeyState = { ...mockKeyState, apiKey: "", isError: true };
    renderDialog();

    expect(screen.queryByTestId("experiment-code")).not.toBeInTheDocument();
    expect(screen.getByText("Couldn't load your API key.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Try again" }));

    expect(mockRetry).toHaveBeenCalledOnce();
  });

  it("orders evaluators in the snippet by the explanation list, not by click order", () => {
    renderDialog();

    // Hallucination is pre-selected; add a later heuristic, then an earlier one.
    toggleEvaluator("Levenshtein");
    toggleEvaluator("Equals");

    const code = getCode();
    expect(code).toContain(
      "from opik.evaluation.metrics import (Equals, LevenshteinRatio, Hallucination)",
    );
    expect(code).toContain(
      "metrics = [Equals(), LevenshteinRatio(), Hallucination()]",
    );
    expect(code.indexOf('"reference"')).toBeLessThan(code.indexOf('"input"'));
  });

  it("asks for the evaluation extra while an LLM judge is selected", () => {
    renderDialog();

    // Hallucination is pre-selected, and it reaches its model through LiteLLM.
    expect(getInstallCommand()).toBe('pip install "opik[evaluation]"');
  });

  it("drops the evaluation extra when only heuristics are selected", () => {
    renderDialog();

    toggleEvaluator("Equals");
    toggleEvaluator("Hallucination");

    expect(getCode()).toContain("metrics = [Equals()]");
    expect(getInstallCommand()).toBe("pip install opik");
  });

  it("keeps display order when an evaluator is removed and re-added", () => {
    renderDialog();

    toggleEvaluator("Equals");
    toggleEvaluator("Context recall");
    toggleEvaluator("Equals");
    toggleEvaluator("Equals");

    expect(getCode()).toContain(
      "metrics = [Equals(), Hallucination(), ContextRecall()]",
    );
  });

  it("orders evaluators picked on mobile by the explanation list", () => {
    mockIsPhone = true;
    renderDialog();

    fireEvent.click(screen.getByTestId("mobile-evaluators"));

    const code = getCode();
    expect(code).toContain(
      "from opik.evaluation.metrics import (Equals, LevenshteinRatio, ContextRecall)",
    );
    expect(code).toContain(
      "metrics = [Equals(), LevenshteinRatio(), ContextRecall()]",
    );
    expect(code.indexOf('"reference"')).toBeLessThan(code.indexOf('"input"'));
  });
});
