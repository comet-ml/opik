import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";

import { EVALUATORS_RULE_TYPE, EvaluatorsRule } from "@/types/automations";
import { DECISION_MODELS } from "@/constants/decisionModels";
import { LLM_SCHEMA_TYPE } from "@/types/llm";
import { TooltipProvider } from "@/ui/tooltip";
import OnlineEvaluationRulePage from "./OnlineEvaluationRulePage";

type RuleQuery = {
  data?: EvaluatorsRule;
  error?: unknown;
  refetch: () => void;
};

const state = vi.hoisted(() => ({
  toggles: {} as { data?: Record<string, boolean>; isPending: boolean },
  rule: {} as RuleQuery,
  canEdit: true,
}));
const mutate = vi.hoisted(() => vi.fn());

vi.mock("@/api/feature-toggle/useFeatureToggle", () => ({
  default: () => state.toggles,
}));
vi.mock("@/api/automations/useRuleById", () => ({ default: () => state.rule }));
vi.mock("@/api/automations/useRuleEnabledMutation", () => ({
  default: () => ({ mutate, isPending: false }),
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({
    permissions: { canUpdateOnlineEvaluationRules: state.canEdit },
  }),
}));
vi.mock("@/store/AppStore", () => ({ useActiveWorkspaceName: () => "ws" }));
vi.mock("@/v2/hooks/useRedirectToOwnProject", () => ({
  useRedirectToOwnProject: vi.fn(),
}));
vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => <a>{children}</a>,
  Navigate: ({ to }: { to: string }) => (
    <div data-testid="navigate" data-to={to} />
  ),
  useParams: () => ({ projectId: "p1", ruleId: "r1" }),
}));
vi.mock("@/shared/BackButton/BackButton", () => ({ default: () => null }));
vi.mock("@/shared/CodeHighlighter/CodeHighlighter", () => ({
  default: ({ data }: { data: string }) => <pre>{data}</pre>,
}));
vi.mock("@/v2/layout/PageBodyScrollContainer/PageBodyScrollContainer", () => ({
  default: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));
vi.mock("@/v2/pages-shared/automations/EvaluationTracesSidebar", () => ({
  EVALUATION_TRACES_VIEW_CONFIG: {},
}));
vi.mock("@/v2/pages-shared/traces/TraceLogsView/TraceLogsView", () => ({
  default: ({ scopeFilters }: { scopeFilters: unknown }) => (
    <div data-testid="traces">{JSON.stringify(scopeFilters)}</div>
  ),
}));
vi.mock("@/v2/pages-shared/automations/RuleLogs", () => ({
  default: ({ ruleId }: { ruleId: string }) => (
    <div data-testid="logs">{ruleId}</div>
  ),
}));
vi.mock(
  "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorPanel",
  () => ({
    default: ({ open }: { open: boolean }) =>
      open ? <div data-testid="editor" /> : null,
  }),
);

const JUDGE = {
  id: "r1",
  name: "Translation accuracy",
  type: EVALUATORS_RULE_TYPE.llm_judge,
  enabled: true,
  sampling_rate: 0.1,
  filters: [{ field: "tags", operator: "contains", value: "prod" }],
  projects: [{ project_id: "p1", project_name: "One" }],
  last_updated_at: "2026-12-30T00:00:00Z",
  last_updated_by: "someone",
  code: {
    model: { name: "gpt-5.5" },
    messages: [{ role: "USER", content: "Is it right? {{output}}" }],
    variables: { output: "output" },
    schema: [
      {
        name: "accuracy",
        type: LLM_SCHEMA_TYPE.BOOLEAN,
        description: "Keeps the meaning",
      },
    ],
    max_cost_usd: 2.5,
  },
} as unknown as EvaluatorsRule;

const withRule = (overrides: object = {}) => {
  state.rule = {
    data: { ...JUDGE, ...overrides } as EvaluatorsRule,
    refetch: vi.fn(),
  };
};

const renderPage = (search = "") => {
  window.history.replaceState(null, "", `/${search}`);
  return render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <TooltipProvider>
        <OnlineEvaluationRulePage />
      </TooltipProvider>
    </QueryParamProvider>,
  );
};

describe("OnlineEvaluationRulePage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    state.toggles = {
      data: { judge_alignment_enabled: true },
      isPending: false,
    };
    state.canEdit = true;
    withRule();
  });

  it("shows the saved config of a judge", () => {
    renderPage();

    [
      "Translation accuracy",
      "Is it right? {{output}}",
      "accuracy",
      "Boolean",
      "Keeps the meaning",
      "10% of matching traces",
      "Tags contains prod",
      "$2.50",
    ].forEach((text) => expect(screen.getByText(text)).toBeInTheDocument());
  });

  it("shows only the data to judge when a rule has no system message", () => {
    renderPage();

    expect(screen.getByText("Data to judge")).toBeInTheDocument();
    expect(screen.queryByText("Instructions")).not.toBeInTheDocument();
  });

  it("shows the code of a code evaluator, without a prompt, scores or cost limit", () => {
    withRule({
      type: EVALUATORS_RULE_TYPE.span_python_code,
      code: { metric: "class MyMetric: pass", arguments: {} },
    });
    renderPage();

    expect(screen.getByText("class MyMetric: pass")).toBeInTheDocument();
    expect(screen.getByText("Spans")).toBeInTheDocument();
    ["Prompt", "Scores", "Cost limit"].forEach((text) =>
      expect(screen.queryByText(text)).not.toBeInTheDocument(),
    );
  });

  it("shows the questions of a decision model before the data, without a prompt", () => {
    withRule({
      code: {
        ...(JUDGE.code as object),
        model: { name: DECISION_MODELS[0].value },
      },
    });
    renderPage();

    const titles = screen
      .getAllByRole("heading", { level: 2 })
      .map((title) => title.textContent);
    expect(titles).toEqual(["Questions", "Data to judge", "Run settings"]);
    expect(screen.getByText("Is it right? {{output}}")).toBeInTheDocument();
    expect(screen.queryByText("Cost limit")).not.toBeInTheDocument();
  });

  it.each([
    ["traces", "traces", '"value":"r1"'],
    ["logs", "logs", "r1"],
  ])("opens the %s tab from a link", (tab, testId, content) => {
    renderPage(`?tab=${tab}`);

    expect(screen.getByTestId(testId)).toHaveTextContent(content);
  });

  it("opens Config when the tab in the link does not exist", () => {
    renderPage("?tab=other");

    expect(screen.getByText("Run settings")).toBeInTheDocument();
  });

  it("lets editors edit and turn off the rule", () => {
    renderPage();

    fireEvent.click(screen.getByRole("switch"));
    expect(mutate).toHaveBeenCalledWith({ ruleId: "r1", enabled: false });

    fireEvent.click(screen.getByRole("button", { name: "Edit" }));
    expect(screen.getByTestId("editor")).toBeInTheDocument();
  });

  it("is read-only without edit permission", () => {
    state.canEdit = false;
    renderPage();

    expect(screen.getByText("Is it right? {{output}}")).toBeInTheDocument();
    expect(screen.getByRole("switch")).toBeDisabled();
    expect(
      screen.queryByRole("button", { name: "Edit" }),
    ).not.toBeInTheDocument();
  });

  it.each([
    ["is off", { judge_alignment_enabled: false }],
    ["could not be loaded", undefined],
  ])("goes back to the list when the flag %s", (_case, data) => {
    state.toggles = { data, isPending: false };
    renderPage();

    expect(screen.getByTestId("navigate")).toHaveAttribute(
      "data-to",
      "/$workspaceName/projects/$projectId/online-evaluation",
    );
  });

  it("waits for the flag instead of going back to the list", () => {
    state.toggles = { isPending: true };
    state.rule = { refetch: vi.fn() };
    renderPage();

    expect(screen.getByTestId("rule-page-loading")).toBeInTheDocument();
    expect(screen.queryByTestId("navigate")).not.toBeInTheDocument();
  });

  it("offers a retry when the rule fails to load, but not when it doesn't exist", () => {
    const refetch = vi.fn();
    state.rule = { error: { response: { status: 500 } }, refetch };
    const { unmount } = renderPage();
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(refetch).toHaveBeenCalledOnce();
    unmount();

    state.rule = { error: { response: { status: 404 } }, refetch };
    renderPage();
    expect(
      screen.getByText("This online evaluation could not be found"),
    ).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "Try again" }),
    ).not.toBeInTheDocument();
  });
});
