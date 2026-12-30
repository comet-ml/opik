import { render, screen } from "@testing-library/react";
import { ColumnDef } from "@tanstack/react-table";
import { describe, expect, it, vi } from "vitest";

import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import { COLUMN_ACTIONS_ID, COLUMN_SELECT_ID } from "@/types/shared";
import EnvironmentsTab from "./EnvironmentsTab";

vi.mock("@/api/environments/useEnvironmentsList", () => ({
  default: () => ({
    data: { content: [{ id: "environment-id", name: "production" }], total: 1 },
    isPending: false,
    isPlaceholderData: false,
    isFetching: false,
  }),
}));
vi.mock("@/shared/DataTable/DataTable", () => ({
  default: ({ columns }: { columns: ColumnDef<unknown>[] }) => (
    <div data-testid="columns">
      {columns
        .map((c) => c.id ?? ("accessorKey" in c ? c.accessorKey : ""))
        .join(",")}
    </div>
  ),
}));
vi.mock("./EnvironmentsActionsPanel", () => ({
  default: () => <div data-testid="actions-panel" />,
}));
vi.mock(
  "@/v2/pages-shared/environments/AddEditEnvironmentDialog/AddEditEnvironmentDialog",
  () => ({ default: () => null }),
);
vi.mock("@/shared/ColumnsButton/ColumnsButton", () => ({
  default: () => null,
}));

const renderTab = (canUpdateEnvironments: boolean) =>
  render(
    <PermissionsProvider
      value={{
        ...DEFAULT_PERMISSIONS,
        permissions: {
          ...DEFAULT_PERMISSIONS.permissions,
          canUpdateEnvironments,
        },
      }}
    >
      <EnvironmentsTab />
    </PermissionsProvider>,
  );

describe("EnvironmentsTab", () => {
  it.each([true, false])(
    "shows the create, select and row actions only with the update permission (%s)",
    (canUpdate) => {
      renderTab(canUpdate);

      const columns = screen.getByTestId("columns").textContent!.split(",");
      expect(
        screen.queryByRole("button", { name: "Create environment" }) !== null,
      ).toBe(canUpdate);
      expect(screen.queryByTestId("actions-panel") !== null).toBe(canUpdate);
      expect(columns.includes(COLUMN_SELECT_ID)).toBe(canUpdate);
      expect(columns.includes(COLUMN_ACTIONS_ID)).toBe(canUpdate);
    },
  );
});
