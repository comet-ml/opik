import React, { useCallback, useRef, useState } from "react";
import { CellContext } from "@tanstack/react-table";
import { MoreHorizontal, Trash } from "lucide-react";
import { Button } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import { WorkspaceMember } from "@/plugins/comet/types";
import { useCancelInviteMutation } from "@/plugins/comet/api/useCancelInviteMutation";
import useWorkspace from "@/plugins/comet/useWorkspace";

const WorkspaceInviteActionsCell = (
  context: CellContext<WorkspaceMember, unknown>,
) => {
  const { email } = context.row.original;
  const resetKeyRef = useRef(0);
  const [open, setOpen] = useState(false);

  const workspace = useWorkspace();
  const { mutate: cancelInvite } = useCancelInviteMutation();

  const cancelInviteHandler = useCallback(() => {
    if (workspace?.workspaceId && email) {
      cancelInvite({ workspaceId: workspace.workspaceId, email });
    }
  }, [workspace?.workspaceId, email, cancelInvite]);

  const handleCancelClick = useCallback(() => {
    setOpen(true);
    resetKeyRef.current = resetKeyRef.current + 1;
  }, []);

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="justify-end p-0"
      stopClickPropagation
    >
      <ConfirmDialog
        key={`cancel-invite-${resetKeyRef.current}`}
        open={open}
        setOpen={setOpen}
        onConfirm={cancelInviteHandler}
        title="Cancel invite"
        description={`Are you sure you want to cancel the invite for ${email}?`}
        confirmText="Cancel invite"
        confirmButtonVariant="destructive"
      />
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button variant="ghost" size="icon" className="size-8">
            <MoreHorizontal className="size-4" />
            <span className="sr-only">Actions menu</span>
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" className="w-52">
          <DropdownMenuItem onClick={handleCancelClick} variant="destructive">
            <Trash className="mr-2 size-4" />
            <span>Cancel invite</span>
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
    </CellWrapper>
  );
};

export default WorkspaceInviteActionsCell;
