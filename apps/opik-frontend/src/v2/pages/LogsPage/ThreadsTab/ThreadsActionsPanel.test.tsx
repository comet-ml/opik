import { describe, it, expect, vi } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import { Thread } from "@/types/traces";
import ThreadsActionsPanel from "./ThreadsActionsPanel";

vi.mock("@/api/traces/useThreadBatchDeleteMutation", () => ({
  default: () => ({ mutate: vi.fn() }),
}));

vi.mock("@/api/automations/useFilteredRulesList", () => ({
  default: () => ({ rules: [], isLoading: false }),
}));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: () => true,
}));

vi.mock("@/v2/pages-shared/traces/AddToDropdown/AddToDropdown", () => ({
  default: () => null,
}));

vi.mock("@/v2/pages-shared/traces/AddTagDialog/AddTagDialog", () => ({
  default: () => null,
  TAG_ENTITY_TYPE: { threads: "threads" },
}));

vi.mock(
  "@/v2/pages-shared/automations/RunEvaluationDialog/RunEvaluationDialog",
  () => ({ default: () => null }),
);

const SELECTED_ROWS = [
  { id: "thread-1", thread_model_id: "thread-model-1" },
] as Thread[];

const renderPanel = (canDeleteTraces: boolean) =>
  render(
    <PermissionsProvider
      value={{
        ...DEFAULT_PERMISSIONS,
        permissions: { ...DEFAULT_PERMISSIONS.permissions, canDeleteTraces },
      }}
    >
      <TooltipProvider>
        <ThreadsActionsPanel
          getDataForExport={async () => SELECTED_ROWS}
          selectedRows={SELECTED_ROWS}
          columnsToExport={["id"]}
          projectName="test-project"
          projectId="test-project-id"
        />
      </TooltipProvider>
    </PermissionsProvider>,
  );

describe("ThreadsActionsPanel", () => {
  it("shows the delete button and confirm dialog when the user can delete traces", () => {
    const { container } = renderPanel(true);

    const trashIcon = container.querySelector(".lucide-trash");
    expect(trashIcon).toBeTruthy();

    fireEvent.click(trashIcon!.closest("button")!);

    expect(screen.getByText("Delete threads", { selector: "h2" })).toBeTruthy();
  });

  it("hides the delete button when the user cannot delete traces", () => {
    const { container } = renderPanel(false);

    expect(container.querySelector(".lucide-trash")).toBeNull();
    expect(screen.getByText("Manage tags")).toBeTruthy();
  });
});
