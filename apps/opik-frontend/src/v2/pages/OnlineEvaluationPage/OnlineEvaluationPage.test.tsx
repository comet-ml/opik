import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";

import { EVALUATORS_RULE_TYPE } from "@/types/automations";
import OnlineEvaluationPage from "./OnlineEvaluationPage";

const state = vi.hoisted(() => ({ isAlignmentOn: false, canEdit: true }));
const navigate = vi.hoisted(() => vi.fn());

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => state.isAlignmentOn,
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({
    permissions: { canUpdateOnlineEvaluationRules: state.canEdit },
  }),
}));
vi.mock("@/store/AppStore", () => ({
  useActiveProjectId: () => "p1",
  useActiveWorkspaceName: () => "ws",
}));
vi.mock("@tanstack/react-router", () => ({ useNavigate: () => navigate }));
vi.mock("@/api/automations/useRulesList", () => ({
  default: () => ({
    data: {
      content: [
        { id: "r1", name: "Accuracy", type: EVALUATORS_RULE_TYPE.llm_judge },
      ],
      total: 1,
      sortable_by: [],
    },
  }),
}));
vi.mock("@/shared/DataTable/DataTable", () => ({
  default: ({
    data,
    onRowClick,
  }: {
    data: { id: string; name: string }[];
    onRowClick?: (row: unknown) => void;
  }) => (
    <button onClick={() => onRowClick?.(data[0])}>
      {onRowClick ? "clickable" : "static"} row
    </button>
  ),
}));
vi.mock("@/shared/DataTablePagination/DataTablePagination", () => ({
  default: () => null,
}));
vi.mock("@/shared/FiltersButton/FiltersButton", () => ({
  default: () => null,
}));
vi.mock("@/shared/ColumnsButton/ColumnsButton", () => ({
  default: () => null,
}));
vi.mock("@/v2/pages-shared/automations/RulesActionsPanel", () => ({
  default: () => null,
}));
vi.mock("@/v2/pages-shared/automations/CreateRuleMenu", () => ({
  default: () => null,
}));
vi.mock("@/v2/pages-shared/automations/RuleTracesCell", () => ({
  default: () => null,
}));
vi.mock("@/v2/pages-shared/automations/EvaluationTracesSidebar", () => ({
  EvaluationTracesSidebar: () => null,
}));
vi.mock(
  "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorPanel",
  () => ({
    default: () => null,
  }),
);

const clickRow = () => {
  render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <OnlineEvaluationPage />
    </QueryParamProvider>,
  );
  fireEvent.click(screen.getByText(/row$/));
};

describe("OnlineEvaluationPage row click", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.history.replaceState(null, "", "/");
    state.isAlignmentOn = false;
    state.canEdit = true;
  });

  it("opens the edit panel when judge alignment is off", async () => {
    clickRow();

    // The window adapter doesn't re-render on its own updates, so check the param that opens the panel.
    await waitFor(() =>
      expect(window.location.search).toContain("editRule=r1"),
    );
    expect(navigate).not.toHaveBeenCalled();
  });

  it("does nothing for people who can't edit when judge alignment is off", () => {
    state.canEdit = false;
    clickRow();

    expect(screen.getByText("static row")).toBeInTheDocument();
  });

  it.each([true, false])(
    "opens the judge page when judge alignment is on (can edit: %s)",
    (canEdit) => {
      state.isAlignmentOn = true;
      state.canEdit = canEdit;
      clickRow();

      expect(navigate).toHaveBeenCalledWith({
        to: "/$workspaceName/projects/$projectId/online-evaluation/$ruleId",
        params: { workspaceName: "ws", projectId: "p1", ruleId: "r1" },
      });
      expect(window.location.search).not.toContain("editRule");
    },
  );
});
