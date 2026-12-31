import React from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import copy from "clipboard-copy";
import api from "@/api/api";
import { TooltipProvider } from "@/ui/tooltip";
import {
  INTEGRATIONS,
  TYPESCRIPT_INTEGRATIONS,
} from "@/constants/integrations";
import usePluginsStore from "@/store/PluginsStore";
import { EXAMPLE_PROMPT, EXAMPLE_RUNS } from "@/integrations/example-runs";
import { trackEvent } from "@/lib/analytics/tracking";
import useAppStore from "@/store/AppStore";
import { GUIDED_MOBILE_ONBOARDING_FLOW_FEATURE_FLAG_KEY } from "@/v2/pages/GetStartedPage/AgentOnboarding/AgentOnboardingContext";
import IntegrationDetailsDialog from "./IntegrationDetailsDialog";

let isPhone = false;
let canLogTraceSpanThread = true;
let projectQuery: { data?: { name: string }; isPending: boolean };
let flags: Record<string, string | undefined> = {};
let apiKey = "test-api-key";

vi.mock("posthog-js/react", () => ({
  useFeatureFlagVariantKey: (key: string) => flags[key],
}));

let keyState = { isLoading: false, isError: false };
const retryApiKey = vi.fn();
const useUserApiKeyState = vi.fn((_options: { enabled?: boolean }) => ({
  apiKey,
  ...keyState,
  retry: retryApiKey,
}));

vi.mock("@/api/auth/useUserApiKey", () => ({
  default: () => apiKey,
  useUserApiKeyState: (options: { enabled?: boolean }) =>
    useUserApiKeyState(options),
}));

vi.mock("@/hooks/useIsPhone", () => ({
  useIsPhone: () => ({
    isPhone,
    isPhonePortrait: isPhone,
    isPhoneLandscape: false,
  }),
}));

vi.mock("@/api/projects/useProjectById", () => ({
  default: () => projectQuery,
}));

vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: { canLogTraceSpanThread } }),
}));

vi.mock("@/shared/CodeMirrorEditor/CodeMirrorEditor", () => ({
  default: ({ value }: { value: string }) => <pre>{value}</pre>,
}));

vi.mock("@tanstack/react-router", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@tanstack/react-router")>()),
  Link: ({
    children,
    search,
  }: {
    children: React.ReactNode;
    search: { name: string; trace: string };
  }) => <a href={`?name=${search.name}&trace=${search.trace}`}>{children}</a>,
}));

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/analytics/tracking")>()),
  trackEvent: vi.fn(),
}));

vi.mock("clipboard-copy", () => ({ default: vi.fn() }));

const post = vi.spyOn(api, "post");

const setFlags = (runButton?: string, guidedMobile?: string) => {
  flags = {
    "run-button-activation-test": runButton,
    [GUIDED_MOBILE_ONBOARDING_FLOW_FEATURE_FLAG_KEY]: guidedMobile,
  };
};

const renderDialog = (id: string) => {
  const integration = [...INTEGRATIONS, ...TYPESCRIPT_INTEGRATIONS].find(
    (item) => item.id === id,
  )!;
  const queryClient = new QueryClient();
  const getUi = () => (
    <QueryClientProvider client={queryClient}>
      <TooltipProvider>
        <IntegrationDetailsDialog
          selectedIntegration={integration}
          onClose={vi.fn()}
        />
      </TooltipProvider>
    </QueryClientProvider>
  );
  const { rerender, unmount } = render(getUi());
  return { ...integration, rerender: () => rerender(getUi()), unmount };
};

const queryRunButton = () => screen.queryByRole("button", { name: "Run" });
const { durationMs } = EXAMPLE_RUNS.openai;
const advance = (ms: number) =>
  act(() => vi.advanceTimersByTimeAsync(ms).then(() => {}));
// Lets the mocked requests finish, long before the recorded time is over.
const SAVE_MS = 10;
const clickRun = async (waitMs = durationMs) => {
  fireEvent.click(queryRunButton()!);
  await advance(waitMs);
};

describe("IntegrationDetailsDialog", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    post.mockReset().mockResolvedValue({ data: undefined });
    isPhone = false;
    canLogTraceSpanThread = true;
    projectQuery = { data: { name: "test-project" }, isPending: false };
    setFlags("test", "control");
    useAppStore.setState({
      activeProjectId: "test-project-id",
      activeWorkspaceName: "test-workspace",
    });
    apiKey = "test-api-key";
    keyState = { isLoading: false, isError: false };
  });

  afterEach(() => {
    cleanup();
    vi.useRealTimers();
  });

  it.each([
    ["desktop", "test", "control", true],
    ["desktop", "control", "control", false],
    ["desktop", undefined, undefined, false],
    ["phone", "control", "control", true],
    ["phone", undefined, undefined, true],
    ["phone", "control", "test", false],
  ])(
    "on %s with run flag %s and guided mobile flag %s, shows Run: %s",
    (device, runButton, guidedMobile, shown) => {
      isPhone = device === "phone";
      setFlags(runButton, guidedMobile);

      renderDialog("openai");

      expect(Boolean(queryRunButton())).toBe(shown);
    },
  );

  it("hides Run without an API key", () => {
    apiKey = "";
    renderDialog("openai");
    expect(queryRunButton()).not.toBeInTheDocument();
  });

  it("hides Run from users who cannot log traces", () => {
    canLogTraceSpanThread = false;
    renderDialog("openai");
    expect(queryRunButton()).not.toBeInTheDocument();
  });

  it("hides Run for an integration without an example", () => {
    renderDialog("gemini");
    expect(queryRunButton()).not.toBeInTheDocument();
  });

  it.each(["test-api-key", ""])(
    "copies code that logs to the user's project and never holds the API key (%j)",
    (key) => {
      apiKey = key;
      for (const { id } of INTEGRATIONS.filter(({ code }) => code)) {
        vi.mocked(copy).mockClear();
        const { unmount } = renderDialog(id);

        fireEvent.click(screen.getByRole("button", { name: "Copy code" }));

        const copied = vi.mocked(copy).mock.calls[0][0];
        expect(copied).toContain('configure(project_name="test-project")');
        expect(copied).not.toContain("test-api-key");
        expect(trackEvent).toHaveBeenLastCalledWith(
          "opik_onboarding_code_copied",
          expect.objectContaining({ integration: id }),
        );
        unmount();
      }
    },
  );

  it("copies the API key next to the code and tracks where", () => {
    renderDialog("gemini");
    fireEvent.click(screen.getByRole("button", { name: "Copy API key" }));

    expect(copy).toHaveBeenCalledExactlyOnceWith("test-api-key");
    expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
      "opik_onboarding_api_key_copied",
      expect.objectContaining({
        location: "integration-dialog",
        integration: "gemini",
      }),
    );
  });

  it.each([
    ["with sign-in", async () => "key", "npx opik-ts configure"],
    ["without sign-in", null, "npx opik-ts configure --use-local"],
  ])("sets up TypeScript on an Opik %s", (_, getUserApiKey, command) => {
    usePluginsStore.setState({ getUserApiKey });
    renderDialog("typescript-sdk");

    expect(screen.getByText(command)).toBeInTheDocument();
    usePluginsStore.setState({ getUserApiKey: null });
  });

  it("doesn't mention an API key when the user has none", () => {
    apiKey = "";
    renderDialog("gemini");
    expect(screen.queryByText(/API key/)).not.toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Copy API key" }),
    ).not.toBeInTheDocument();
  });

  it("offers the coding agent prompt, except for OpenClaw", () => {
    const { unmount } = renderDialog("gemini");
    const pageUrl = window.location.href;

    fireEvent.click(screen.getByRole("button", { name: "Open in Claude" }));
    window.location.href = pageUrl;

    expect(copy).toHaveBeenCalledExactlyOnceWith(
      expect.stringMatching(
        /OPIK_API_KEY=test-api-key\n.*\nOPIK_PROJECT_NAME=test-project/,
      ),
    );
    expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
      "opik_onboarding_prompt_action",
      expect.objectContaining({
        action: "open_claude_desktop",
        integration: "gemini",
      }),
    );
    unmount();

    renderDialog("openclaw");
    expect(
      screen.queryByRole("button", { name: "Open in Claude" }),
    ).not.toBeInTheDocument();
  });

  it("loads the API key only while an integration is open", () => {
    renderDialog("gemini");
    expect(useUserApiKeyState).toHaveBeenLastCalledWith({ enabled: true });

    cleanup();
    render(
      <QueryClientProvider client={new QueryClient()}>
        <IntegrationDetailsDialog onClose={vi.fn()} />
      </QueryClientProvider>,
    );
    expect(useUserApiKeyState).toHaveBeenLastCalledWith({ enabled: false });
  });

  it("holds the coding agent prompt and the code back while the API key loads", () => {
    keyState = { isLoading: true, isError: false };
    renderDialog("gemini");

    expect(
      screen.queryByRole("button", { name: "Open in Claude" }),
    ).not.toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Copy code" }),
    ).not.toBeInTheDocument();
    expect(
      screen.getByText(/Run the following code to get started/),
    ).toBeInTheDocument();
    expect(
      screen.queryByText("Couldn't load your API key."),
    ).not.toBeInTheDocument();
  });

  it("offers one retry instead of the prompt and the code when the API key fails to load", () => {
    keyState = { isLoading: false, isError: true };
    renderDialog("gemini");

    expect(
      screen.queryByRole("button", { name: "Open in Claude" }),
    ).not.toBeInTheDocument();
    expect(
      screen.queryByText(/Run the following code to get started/),
    ).not.toBeInTheDocument();
    expect(screen.getByText("Couldn't load your API key.")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(retryApiKey).toHaveBeenCalledOnce();
  });

  it.each([EXAMPLE_RUNS.openai, EXAMPLE_RUNS.anthropic])(
    "saves the $integrationId example and shows what the code on screen prints",
    async ({ integrationId, model, answer, durationMs }) => {
      const { code } = renderDialog(integrationId);
      expect(code).toContain(`prompt = "${EXAMPLE_PROMPT}"`);
      expect(code).toContain(`model="${model}"`);
      expect(code).toContain('print("Question:", prompt)');
      expect(code).toContain('print("Answer:", ');

      await clickRun(durationMs);

      const console = within(screen.getByRole("log"));
      expect(console.getByText(/No code or model runs now/)).toBeVisible();
      expect(console.getByText(`Question: ${EXAMPLE_PROMPT}`)).toBeVisible();
      expect(console.getByText(`Answer: ${answer}`)).toBeVisible();
      const [[, { traces }], [, { spans }]] = post.mock.calls as [
        string,
        Record<string, Record<string, unknown>[]>,
      ][];
      expect(traces).toHaveLength(1);
      expect(spans).toHaveLength(1);
      expect(
        console.getByRole("link", { name: "View it in test-project" }),
      ).toHaveAttribute("href", `?name=test-project&trace=${traces[0].id}`);
      expect(spans[0]).toMatchObject({ project_name: "test-project", model });
      expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
        "opik_onboarding_example_run",
        expect.objectContaining({
          integration: integrationId,
          status: "saved",
        }),
      );
    },
  );

  it("saves at once and shows the answer only after the recorded time", async () => {
    renderDialog("openai");

    await clickRun(durationMs - 1);

    const console = within(screen.getByRole("log"));
    expect(post).toHaveBeenCalledTimes(2);
    expect(console.getByText("Running...")).toBeVisible();
    expect(console.queryByText(/Answer:/)).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Running..." })).toBeDisabled();

    await advance(1);

    expect(console.getByText(/Answer:/)).toBeVisible();
    expect(console.queryByText("Running...")).not.toBeInTheDocument();
    expect(queryRunButton()).toBeEnabled();
  });

  it("waits for a save that takes longer than the recorded time", async () => {
    let save: (value: unknown) => void = () => {};
    post.mockReturnValueOnce(new Promise((resolve) => (save = resolve)));
    renderDialog("openai");

    await clickRun(durationMs * 2);
    const console = within(screen.getByRole("log"));
    expect(console.queryByText(/Answer:/)).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Running..." })).toBeDisabled();

    save({ data: undefined });
    await advance(SAVE_MS);
    expect(console.getByText(/Answer:/)).toBeVisible();
  });

  it("still saves the run when the dialog closes during the replay", async () => {
    const { unmount } = renderDialog("openai");

    fireEvent.click(queryRunButton()!);
    unmount();
    await advance(SAVE_MS);

    expect(post).toHaveBeenCalledTimes(2);
    expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
      "opik_onboarding_example_run",
      expect.objectContaining({ status: "saved" }),
    );
  });

  it("shows a failed save at once, and a retry replays the run but sends only the span", async () => {
    post
      .mockResolvedValueOnce({ data: undefined })
      .mockRejectedValueOnce(new Error("Network Error"));
    renderDialog("openai");

    await clickRun(SAVE_MS);

    const console = within(screen.getByRole("log"));
    expect(console.getByText(/was not saved/)).toHaveTextContent(
      "Network Error",
    );
    expect(console.queryByText(/Answer:/)).not.toBeInTheDocument();
    expect(console.queryByRole("link")).not.toBeInTheDocument();
    expect(trackEvent).toHaveBeenLastCalledWith(
      "opik_onboarding_example_run",
      expect.objectContaining({ status: "failed" }),
    );

    await clickRun(durationMs - 1);
    expect(console.queryByText(/Answer:/)).not.toBeInTheDocument();

    await advance(1);
    expect(console.getByText(/Answer:/)).toBeVisible();
    expect(console.queryByText(/was not saved/)).not.toBeInTheDocument();
    // The failed attempt sent the trace and the span.
    expect(post.mock.calls.slice(2)).toEqual([post.mock.calls[1]]);
  });

  it("logs a new example on the next click", async () => {
    renderDialog("openai");

    await clickRun();
    await clickRun();

    const traceIds = [0, 2].map(
      (call) =>
        (post.mock.calls[call][1] as { traces: { id: string }[] }).traces[0].id,
    );
    expect(new Set(traceIds).size).toBe(2);
  });

  it("sends the trace again when the trace itself was not saved", async () => {
    post.mockRejectedValueOnce(new Error("Network Error"));
    renderDialog("openai");

    await clickRun(SAVE_MS);
    expect(screen.getByText(/was not saved/)).toBeVisible();
    await clickRun();

    expect(post.mock.calls.map(([url]) => url)).toEqual([
      "/v1/private/traces/batch",
      "/v1/private/traces/batch",
      "/v1/private/spans/batch",
    ]);
  });

  it("disables Run until the name of the active project has loaded", () => {
    projectQuery = { isPending: true };
    const { rerender } = renderDialog("openai");
    expect(queryRunButton()).toBeDisabled();

    projectQuery = { data: { name: "test-project" }, isPending: false };
    rerender();
    expect(queryRunButton()).toBeEnabled();
  });

  it("uses the project name of the snippet when there is no active project", async () => {
    useAppStore.setState({ activeProjectId: null });
    projectQuery = { isPending: true };
    renderDialog("openai");

    await clickRun();

    expect(
      screen.getByRole("link", { name: "View it in my-ai-project" }),
    ).toBeVisible();
    expect(post.mock.calls[0][1]).toMatchObject({
      traces: [{ project_name: "my-ai-project" }],
    });
  });

  it("links to the project the run was saved to", async () => {
    const { rerender } = renderDialog("openai");
    await clickRun();

    projectQuery = { data: { name: "other-project" }, isPending: false };
    rerender();

    expect(
      screen.getByRole("link", { name: "View it in test-project" }),
    ).toHaveAttribute("href", expect.stringContaining("?name=test-project&"));
  });
});
