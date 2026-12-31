import { afterEach, expect, it, vi } from "vitest";
import {
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from "@testing-library/react";
import copy from "clipboard-copy";
import { TooltipProvider } from "@/ui/tooltip";
import { trackEvent } from "@/lib/analytics/tracking";
import IntegrationFirstTrace from "./IntegrationFirstTrace";

let hasApiKeys = true;
vi.mock("@/hooks/useHasApiKeys", () => ({ default: () => hasApiKeys }));

let isKeyError = false;
const retry = vi.fn();
vi.mock("@/api/auth/useUserApiKey", () => ({
  default: () => (isKeyError ? "" : "test-api-key"),
  useUserApiKeyState: () => ({
    apiKey: isKeyError ? "" : "test-api-key",
    isLoading: false,
    isError: isKeyError,
    retry,
  }),
}));
vi.mock("./IntegrationExplorerContext", () => ({
  useIntegrationExplorer: () => ({ source: "get-started" }),
}));
vi.mock("@/store/AppStore", () => ({
  useActiveWorkspaceName: () => "my-workspace",
}));
vi.mock("posthog-js/react", () => ({ useFeatureFlagVariantKey: () => null }));
vi.mock("clipboard-copy", () => ({ default: vi.fn() }));
vi.mock("@/shared/CodeMirrorEditor/CodeMirrorEditor", () => ({
  default: ({ value }: { value: string }) => <pre>{value}</pre>,
}));
vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/analytics/tracking")>()),
  trackEvent: vi.fn(),
}));

const renderSection = () =>
  render(
    <TooltipProvider>
      <IntegrationFirstTrace />
    </TooltipProvider>,
  );

afterEach(() => {
  cleanup();
  isKeyError = false;
  hasApiKeys = true;
});

it("does not mention an API key on an Opik without sign-in", () => {
  hasApiKeys = false;
  isKeyError = false;
  renderSection();

  expect(
    screen.getByText("uvx opik configure --use_local"),
  ).toBeInTheDocument();
  expect(screen.queryByText(/Paste your API key/)).not.toBeInTheDocument();
  expect(
    screen.queryByRole("button", { name: "Copy API key" }),
  ).not.toBeInTheDocument();
});

it("offers a retry in the key step when the key fails to load", () => {
  isKeyError = true;
  renderSection();

  // The first one is the key step, the second one the prompt.
  fireEvent.click(screen.getAllByRole("button", { name: "Try again" })[0]);
  expect(retry).toHaveBeenCalled();
  expect(screen.getAllByRole("button", { name: "Try again" })).toHaveLength(2);
});

it("opens an example that runs without a model key or an installed package", () => {
  renderSection();
  fireEvent.click(screen.getByRole("button", { name: "Run an example" }));
  expect(trackEvent).toHaveBeenLastCalledWith(
    "opik_onboarding_integration_opened",
    expect.objectContaining({
      integration: "first-trace-example",
      source: "get-started",
    }),
  );

  const dialog = within(screen.getByRole("dialog"));
  const copyButtons = dialog
    .getAllByRole("button")
    .filter((button) => !button.textContent);
  fireEvent.click(copyButtons[0]);
  const code = vi.mocked(copy).mock.lastCall![0];
  expect(code).toContain('@opik.track(project_name="my-ai-project")');
  expect(code).not.toContain("test-api-key");

  fireEvent.click(copyButtons[1]);
  expect(copy).toHaveBeenLastCalledWith(
    "uv run --no-project --with opik first_trace.py",
  );
});

it("copies and tracks each terminal step, next to the prompt for an agent", () => {
  renderSection();
  // `opik configure` offers the default workspace, which can be another one.
  expect(screen.getByText("my-workspace")).toBeInTheDocument();

  const buttons = screen.getAllByRole("button");
  const keyIndex = buttons.indexOf(
    screen.getByRole("button", { name: "Copy API key" }),
  );
  const expectCopied = (event: string) => {
    expect(trackEvent).toHaveBeenLastCalledWith(
      event,
      expect.objectContaining({ location: "first-trace" }),
    );
    return expect(vi.mocked(copy).mock.lastCall![0]);
  };

  fireEvent.click(buttons[keyIndex - 1]);
  expectCopied("opik_onboarding_setup_copied").toBe("uvx opik configure");

  fireEvent.click(buttons[keyIndex]);
  expectCopied("opik_onboarding_api_key_copied").toBe("test-api-key");

  expect(
    screen.getByText("Give this prompt to your coding agent"),
  ).toBeInTheDocument();
});
