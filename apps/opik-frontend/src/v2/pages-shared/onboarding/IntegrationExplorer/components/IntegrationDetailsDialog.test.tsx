import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import copy from "clipboard-copy";
import api from "@/api/api";
import { TooltipProvider } from "@/ui/tooltip";
import { INTEGRATIONS } from "@/constants/integrations";
import { EXAMPLE_PROMPT, EXAMPLE_RUNS } from "@/integrations/example-runs";
import { trackEvent } from "@/lib/analytics/tracking";
import useAppStore from "@/store/AppStore";
import { GUIDED_MOBILE_ONBOARDING_FLOW_FEATURE_FLAG_KEY } from "@/v2/pages/GetStartedPage/AgentOnboarding/AgentOnboardingContext";
import IntegrationDetailsDialog from "./IntegrationDetailsDialog";

let isPhone = false;
let canLogTraceSpanThread = true;
let projectQuery: { data?: { name: string }; isPending: boolean };
let flags: Record<string, string | undefined> = {};

vi.mock("posthog-js/react", () => ({
  useFeatureFlagVariantKey: (key: string) => flags[key],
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
    search: { name: string };
  }) => <a href={`?name=${search.name}`}>{children}</a>,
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
  const integration = INTEGRATIONS.find((item) => item.id === id)!;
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
  const { rerender } = render(getUi());
  return { ...integration, rerender: () => rerender(getUi()) };
};

const queryRunButton = () => screen.queryByRole("button", { name: "Run" });
const clickRun = () => fireEvent.click(queryRunButton()!);

describe("IntegrationDetailsDialog", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    post.mockReset().mockResolvedValue({ data: undefined });
    isPhone = false;
    canLogTraceSpanThread = true;
    projectQuery = { data: { name: "test-project" }, isPending: false };
    setFlags("test", "control");
    useAppStore.setState({
      activeProjectId: "test-project-id",
      activeWorkspaceName: "test-workspace",
      user: { ...useAppStore.getState().user, apiKey: "test-api-key" },
    });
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
    useAppStore.setState({
      user: { ...useAppStore.getState().user, apiKey: "" },
    });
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

  it("copies the code, set to log to the user's project", () => {
    const { title } = renderDialog("openai");
    const step = screen.getByText(
      `2. Run the following code to get started with ${title}`,
    ).parentElement!.parentElement!;

    fireEvent.click(within(step).getAllByRole("button").at(-1)!);

    expect(copy).toHaveBeenCalledWith(
      expect.stringContaining('configure(project_name="test-project")'),
    );
  });

  it.each([EXAMPLE_RUNS.openai, EXAMPLE_RUNS.anthropic])(
    "saves the $integrationId example and shows what the code on screen prints",
    async ({ integrationId, model, answer }) => {
      const { code } = renderDialog(integrationId);
      expect(code).toContain(`prompt = "${EXAMPLE_PROMPT}"`);
      expect(code).toContain(`model="${model}"`);
      expect(code).toContain('print("Question:", prompt)');
      expect(code).toContain('print("Answer:", ');

      clickRun();

      const console = within(screen.getByRole("log"));
      expect(console.getByText(/does not execute this code/)).toBeVisible();
      expect(
        await console.findByText(`Question: ${EXAMPLE_PROMPT}`),
      ).toBeVisible();
      expect(console.getByText(`Answer: ${answer}`)).toBeVisible();
      expect(
        console.getByRole("link", { name: "View it in test-project" }),
      ).toHaveAttribute("href", "?name=test-project");

      const [[, { traces }], [, { spans }]] = post.mock.calls as [
        string,
        Record<string, Record<string, unknown>[]>,
      ][];
      expect(traces).toHaveLength(1);
      expect(spans).toHaveLength(1);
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

  it("shows an error and no answer when the span is not saved, and a retry sends only the span", async () => {
    post
      .mockResolvedValueOnce({ data: undefined })
      .mockRejectedValueOnce(new Error("Network Error"));
    renderDialog("openai");

    clickRun();

    const console = within(screen.getByRole("log"));
    expect(await console.findByText(/was not saved/)).toHaveTextContent(
      "Network Error",
    );
    expect(console.queryByText(/Answer:/)).not.toBeInTheDocument();
    expect(console.queryByRole("link")).not.toBeInTheDocument();
    expect(trackEvent).toHaveBeenLastCalledWith(
      "opik_onboarding_example_run",
      expect.objectContaining({ status: "failed" }),
    );

    clickRun();

    expect(await console.findByText(/Answer:/)).toBeVisible();
    expect(console.queryByText(/was not saved/)).not.toBeInTheDocument();
    // The failed attempt sent the trace and the span.
    expect(post.mock.calls.slice(2)).toEqual([post.mock.calls[1]]);
  });

  it("disables Run while saving and logs a new example on the next click", async () => {
    let save: (value: unknown) => void = () => {};
    post.mockReturnValueOnce(new Promise((resolve) => (save = resolve)));
    renderDialog("openai");

    clickRun();
    expect(
      await screen.findByRole("button", { name: "Running..." }),
    ).toBeDisabled();

    save({ data: undefined });
    await waitFor(() => expect(queryRunButton()).toBeEnabled());
    clickRun();
    await waitFor(() => expect(post).toHaveBeenCalledTimes(4));

    const traceIds = [0, 2].map(
      (call) =>
        (post.mock.calls[call][1] as { traces: { id: string }[] }).traces[0].id,
    );
    expect(new Set(traceIds).size).toBe(2);
  });

  it("sends the trace again when the trace itself was not saved", async () => {
    post.mockRejectedValueOnce(new Error("Network Error"));
    renderDialog("openai");

    clickRun();
    await screen.findByText(/was not saved/);
    clickRun();
    await screen.findByText(/Answer:/);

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

    clickRun();

    expect(
      await screen.findByRole("link", { name: "View it in my-ai-project" }),
    ).toBeVisible();
    expect(post.mock.calls[0][1]).toMatchObject({
      traces: [{ project_name: "my-ai-project" }],
    });
  });

  it("links to the project the run was saved to", async () => {
    const { rerender } = renderDialog("openai");
    clickRun();
    await screen.findByText(/Answer:/);

    projectQuery = { data: { name: "other-project" }, isPending: false };
    rerender();

    expect(
      screen.getByRole("link", { name: "View it in test-project" }),
    ).toHaveAttribute("href", "?name=test-project");
  });
});
