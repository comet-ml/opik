import React, { useCallback, useRef, useState } from "react";
import { CellContext } from "@tanstack/react-table";
import { MoreHorizontal, Pencil, Copy, Trash } from "lucide-react";

import { Button } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import { Dashboard } from "@/types/dashboard";
import DashboardDialog from "@/v2/pages-shared/dashboards/DashboardDialog/DashboardDialog";
import { usePermissions } from "@/contexts/PermissionsContext";
import useDeleteDashboards from "@/v2/pages-shared/dashboards/hooks/useDeleteDashboards";

export type DashboardRowActionsMeta = {
  projectId?: string;
};

const DashboardRowActionsCell: React.FunctionComponent<
  CellContext<Dashboard, unknown>
> = (context) => {
  const resetKeyRef = useRef(0);
  const dashboard = context.row.original;
  const { projectId } = (context.column.columnDef.meta?.custom ??
    {}) as DashboardRowActionsMeta;

  const {
    permissions: {
      canCreateDashboards,
      canEditDashboards,
      canDeleteDashboards,
    },
  } = usePermissions();

  const deleteDashboards = useDeleteDashboards(projectId);

  const [open, setOpen] = useState<boolean>(false);
  const [openEdit, setOpenEdit] = useState<boolean>(false);
  const [openClone, setOpenClone] = useState<boolean>(false);
  const [openConfirmDialog, setOpenConfirmDialog] = useState<boolean>(false);

  const deleteDashboard = useCallback(
    () => deleteDashboards([dashboard.id]),
    [dashboard.id, deleteDashboards],
  );

  const handleEdit = useCallback(() => {
    setOpenEdit(true);
    setOpen(false);
    resetKeyRef.current = resetKeyRef.current + 1;
  }, []);

  const handleClone = useCallback(() => {
    setOpenClone(true);
    setOpen(false);
    resetKeyRef.current = resetKeyRef.current + 1;
  }, []);

  const handleDelete = useCallback(() => {
    setOpenConfirmDialog(true);
    setOpen(false);
  }, []);

  if (!canEditDashboards && !canCreateDashboards && !canDeleteDashboards) {
    return null;
  }

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className="justify-end p-0"
      stopClickPropagation
    >
      <DropdownMenu open={open} onOpenChange={setOpen}>
        <DropdownMenuTrigger asChild>
          <Button variant="minimal" size="icon" className="-mr-2.5">
            <span className="sr-only">Actions menu</span>
            <MoreHorizontal className="size-4" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" className="w-52">
          {canEditDashboards && (
            <DropdownMenuItem onClick={handleEdit}>
              <Pencil className="mr-2 size-4" />
              Edit
            </DropdownMenuItem>
          )}
          {canCreateDashboards && (
            <DropdownMenuItem onClick={handleClone}>
              <Copy className="mr-2 size-4" />
              Duplicate
            </DropdownMenuItem>
          )}
          {(canEditDashboards || canCreateDashboards) &&
            canDeleteDashboards && <DropdownMenuSeparator />}
          {canDeleteDashboards && (
            <DropdownMenuItem onClick={handleDelete} variant="destructive">
              <Trash className="mr-2 size-4" />
              Delete
            </DropdownMenuItem>
          )}
        </DropdownMenuContent>
      </DropdownMenu>
      <DashboardDialog
        mode="edit"
        projectId={projectId}
        key={`edit-${resetKeyRef.current}`}
        dashboard={dashboard}
        open={openEdit}
        setOpen={setOpenEdit}
      />
      <DashboardDialog
        mode="clone"
        projectId={projectId}
        key={`clone-${resetKeyRef.current}`}
        dashboard={dashboard}
        open={openClone}
        setOpen={setOpenClone}
      />
      <ConfirmDialog
        key={`delete-${resetKeyRef.current}`}
        open={openConfirmDialog}
        setOpen={setOpenConfirmDialog}
        onConfirm={deleteDashboard}
        title="Delete dashboard"
        description="Are you sure you want to delete this dashboard? This action cannot be undone."
        confirmText="Delete dashboard"
        confirmButtonVariant="destructive"
      />
    </CellWrapper>
  );
};

export default DashboardRowActionsCell;
