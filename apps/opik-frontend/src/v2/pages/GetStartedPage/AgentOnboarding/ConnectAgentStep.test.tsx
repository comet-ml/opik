import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import ConnectAgentStep from "./ConnectAgentStep";

let keyState = { apiKey: "", isLoading: false, isError: false };
let flow = "connect-to-ollie";
const retry = vi.fn();

vi.mock("@/api/auth/useUserApiKey", () => ({
  default: () => keyState.apiKey,
  useUserApiKeyState: () => ({ ...keyState, retry }),
}));
vi.mock(
  "@/v2/pages-shared/onboarding/useOnboardingFlow",
  async (importOriginal) => ({
    ...(await importOriginal<
      typeof import("@/v2/pages-shared/onboarding/useOnboardingFlow")
    >()),
    useOnboardingFlow: () => flow,
    useTrackOnboardingEvent: () => vi.fn(),
  }),
);
vi.mock("./AgentOnboardingContext", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./AgentOnboardingContext")>()),
  useAgentOnboarding: () => ({ goToStep: vi.fn(), agentName: "test-agent" }),
}));
vi.mock("./useAgentSetupProgress", () => ({
  default: () => ({ traceReceived: false }),
}));
vi.mock("@/api/agent-sandbox/useSandboxConnectionStatus", () => ({
  default: () => ({ data: undefined }),
}));
vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => false,
}));
vi.mock("./ConnectToOllieTab", () => ({
  default: () => <div>ollie setup</div>,
}));
vi.mock("@/v2/pages-shared/onboarding/InstallWithAITab", () => ({
  default: () => <div>agent prompt setup</div>,
}));
vi.mock("./ManualIntegrationList", () => ({ default: () => null }));
vi.mock("./ManualIntegrationDetail", () => ({ default: () => null }));
vi.mock("./CopyApiKeyButton", () => ({ default: () => null }));
vi.mock("./ShowDemoProjectButton", () => ({ default: () => null }));

const ERROR = "Couldn't load your API key.";

describe("ConnectAgentStep", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    flow = "connect-to-ollie";
    keyState = { apiKey: "test-api-key", isLoading: false, isError: false };
  });

  afterEach(cleanup);

  it("shows Ollie setup once the key has loaded", () => {
    render(<ConnectAgentStep />);
    expect(screen.getByText("ollie setup")).toBeInTheDocument();
  });

  it("keeps the Ollie variant on its own tab while the key loads", () => {
    keyState = { apiKey: "", isLoading: true, isError: false };
    render(<ConnectAgentStep />);

    expect(screen.queryByText("agent prompt setup")).not.toBeInTheDocument();
    expect(screen.queryByText("ollie setup")).not.toBeInTheDocument();
    expect(screen.queryByText(ERROR)).not.toBeInTheDocument();
  });

  it("offers a retry on the Ollie tab when the key fails to load", () => {
    keyState = { apiKey: "", isLoading: false, isError: true };
    render(<ConnectAgentStep />);

    expect(screen.queryByText("agent prompt setup")).not.toBeInTheDocument();
    expect(screen.getByText(ERROR)).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(retry).toHaveBeenCalledOnce();
  });

  it("switches to the agent prompt for a user with no key, as before", () => {
    keyState = { apiKey: "", isLoading: false, isError: false };
    render(<ConnectAgentStep />);
    expect(screen.getByText("agent prompt setup")).toBeInTheDocument();
  });

  it.each([
    ["test-api-key", "ollie setup"],
    ["", "agent prompt setup"],
  ])("once loading ends with key %j, shows %s", (apiKey, shown) => {
    keyState = { apiKey: "", isLoading: true, isError: false };
    const { rerender } = render(<ConnectAgentStep />);

    keyState = { apiKey, isLoading: false, isError: false };
    rerender(<ConnectAgentStep />);
    expect(screen.getByText(shown)).toBeInTheDocument();
  });

  it("always shows the agent prompt in the control variant", () => {
    flow = "control";
    for (const state of [
      { apiKey: "test-api-key", isLoading: false, isError: false },
      { apiKey: "", isLoading: true, isError: false },
      { apiKey: "", isLoading: false, isError: true },
    ]) {
      keyState = state;
      const { unmount } = render(<ConnectAgentStep />);
      expect(screen.getByText("agent prompt setup")).toBeInTheDocument();
      unmount();
    }
  });
});
