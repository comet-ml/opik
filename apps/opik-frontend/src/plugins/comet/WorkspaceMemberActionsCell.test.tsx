import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { CellContext } from "@tanstack/react-table";
import WorkspaceMemberActionsCell from "./WorkspaceMemberActionsCell";
import { WorkspaceMember } from "./types";

const mutations = vi.hoisted(() => ({
  removeFromTeam: vi.fn(),
  cancelInvite: vi.fn(),
}));

vi.mock("@/plugins/comet/useWorkspace", () => ({
  default: () => ({ workspaceId: "workspace-1" }),
}));
vi.mock("@/plugins/comet/api/useRemoveFromTeamMutation", () => ({
  useRemoveFromTeamMutation: () => ({ mutate: mutations.removeFromTeam }),
}));
vi.mock("@/plugins/comet/api/useCancelInviteMutation", () => ({
  useCancelInviteMutation: () => ({ mutate: mutations.cancelInvite }),
}));
// the menu itself is not under test: render its items in place
vi.mock("@/ui/dropdown-menu", () => {
  const Plain = ({ children }: { children: React.ReactNode }) => (
    <>{children}</>
  );
  return {
    DropdownMenu: Plain,
    DropdownMenuTrigger: Plain,
    DropdownMenuContent: Plain,
    DropdownMenuItem: ({
      children,
      onClick,
    }: {
      children: React.ReactNode;
      onClick: () => void;
    }) => <button onClick={onClick}>{children}</button>,
  };
});

const renderCell = (row: Partial<WorkspaceMember>) =>
  render(
    <WorkspaceMemberActionsCell
      {...({
        row: { original: row },
        column: { columnDef: {} },
        table: { options: {} },
      } as unknown as CellContext<WorkspaceMember, unknown>)}
    />,
  );

describe("WorkspaceMemberActionsCell", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("cancels the invite of a row that is still a pending email invite", () => {
    renderCell({ email: "invited@example.com", isMember: false });

    expect(screen.queryByText("Delete")).not.toBeInTheDocument();
    fireEvent.click(screen.getByText("Cancel invite"));
    fireEvent.click(screen.getByRole("button", { name: "Cancel invite" }));

    expect(mutations.cancelInvite).toHaveBeenCalledWith({
      workspaceId: "workspace-1",
      email: "invited@example.com",
    });
    expect(mutations.removeFromTeam).not.toHaveBeenCalled();
  });

  it("removes a member from the workspace", () => {
    renderCell({ userName: "alice", email: "a@example.com", isMember: true });

    expect(screen.queryByText("Cancel invite")).not.toBeInTheDocument();
    fireEvent.click(screen.getByText("Delete"));
    fireEvent.click(screen.getByRole("button", { name: "Remove user" }));

    expect(mutations.removeFromTeam).toHaveBeenCalledWith({
      teamId: "workspace-1",
      userName: "alice",
    });
    expect(mutations.cancelInvite).not.toHaveBeenCalled();
  });
});
