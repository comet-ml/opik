import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from "@testing-library/react";
import copy from "clipboard-copy";
import { TooltipProvider } from "@/ui/tooltip";
import useAppStore from "@/store/AppStore";
import type { UserApiKeyState } from "@/api/auth/useUserApiKey";
import InstallWithAITab from "./InstallWithAITab";

let keyState: UserApiKeyState;

vi.mock("@/api/auth/useUserApiKey", () => ({
  useUserApiKeyState: () => keyState,
}));
vi.mock("posthog-js/react", () => ({ useFeatureFlagVariantKey: () => null }));
vi.mock("clipboard-copy", () => ({ default: vi.fn() }));

const givenKey = (state: Partial<UserApiKeyState>) => {
  keyState = {
    apiKey: "",
    isLoading: false,
    isError: false,
    retry: vi.fn(),
    ...state,
  };
};

const renderTab = () =>
  render(
    <TooltipProvider>
      <InstallWithAITab traceReceived={false} agentName="my-agent" />
    </TooltipProvider>,
  );

const openButton = () =>
  screen.queryByRole("button", { name: /Open in Claude/ });

describe("InstallWithAITab", () => {
  beforeEach(() => {
    vi.mocked(copy).mockClear();
    useAppStore.setState({ activeWorkspaceName: "test-workspace" });
  });

  afterEach(cleanup);

  it("offers the prompt with the user's key", () => {
    givenKey({ apiKey: "test-api-key" });
    renderTab();

    expect(openButton()).toBeInTheDocument();

    const promptHeader = screen.getByText("Prompt").parentElement!;
    fireEvent.click(within(promptHeader).getByRole("button"));

    expect(copy).toHaveBeenCalledExactlyOnceWith(
      expect.stringContaining("OPIK_API_KEY=test-api-key"),
    );
    expect(copy).toHaveBeenCalledWith(
      expect.stringContaining("OPIK_WORKSPACE=test-workspace"),
    );
  });

  it("offers the prompt when there is no key to load", () => {
    givenKey({});
    renderTab();

    expect(openButton()).toBeInTheDocument();
  });

  it("holds the prompt back while the key loads", () => {
    givenKey({ isLoading: true });
    renderTab();

    expect(openButton()).not.toBeInTheDocument();
    expect(screen.queryByText(/OPIK_WORKSPACE/)).not.toBeInTheDocument();
  });

  it("says the key couldn't load and retries on request", () => {
    givenKey({ isError: true });
    renderTab();

    expect(openButton()).not.toBeInTheDocument();
    expect(screen.getByText("Couldn't load your API key.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Try again" }));

    expect(keyState.retry).toHaveBeenCalledOnce();
  });
});
