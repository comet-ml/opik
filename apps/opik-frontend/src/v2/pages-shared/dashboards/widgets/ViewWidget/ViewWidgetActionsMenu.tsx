import React, { useState } from "react";
import {
  ArrowUpDown,
  Copy,
  MoreHorizontal,
  Pencil,
  RefreshCw,
  Trash,
} from "lucide-react";
import { useShallow } from "zustand/react/shallow";

import { Button } from "@/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuSub,
  DropdownMenuSubContent,
  DropdownMenuSubTrigger,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import {
  useDashboardStore,
  selectDeleteWidget,
  selectDuplicateWidget,
  selectMoveWidget,
  selectRuntimeConfig,
  selectSections,
} from "@/store/DashboardStore";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import ViewVersionHistory from "./ViewVersionHistory";
import useViewVersionSwitch from "./useViewVersionSwitch";

type ViewWidgetActionsMenuProps = {
  sectionId: string;
  widgetId: string;
  widgetTitle: string;
  viewId?: string;
  version?: number;
  onRefresh?: () => void;
  onEditInOllie?: () => void;
  onDuplicateInOllie?: () => void;
};

const ViewWidgetActionsMenu: React.FunctionComponent<
  ViewWidgetActionsMenuProps
> = ({
  sectionId,
  widgetId,
  widgetTitle,
  viewId,
  version,
  onRefresh,
  onEditInOllie,
  onDuplicateInOllie,
}) => {
  const [open, setOpen] = useState(false);
  const [deleteDialogOpen, setDeleteDialogOpen] = useState(false);
  const duplicateWidget = useDashboardStore(selectDuplicateWidget);
  const deleteWidget = useDashboardStore(selectDeleteWidget);
  const sections = useDashboardStore(useShallow(selectSections));
  const moveWidget = useDashboardStore(selectMoveWidget);
  const otherSections = sections.filter((s) => s.id !== sectionId);
  const versionSwitch = useViewVersionSwitch({
    sectionId,
    widgetId,
    viewId,
    version,
  });

  const handleRemove = () => {
    const runtimeConfig = selectRuntimeConfig(useDashboardStore.getState());
    trackEvent(OpikEvent.DASHBOARD_VIEW_WIDGET_REMOVED, {
      dashboard_id: runtimeConfig.dashboardId,
      dashboard_scope: runtimeConfig.dashboardScope,
      widget_id: widgetId,
      view_id: viewId,
    });
    deleteWidget(sectionId, widgetId);
  };

  const run = (action: () => void) => (e: React.MouseEvent) => {
    e.stopPropagation();
    action();
  };

  return (
    <>
      <DropdownMenu open={open} onOpenChange={setOpen}>
        <DropdownMenuTrigger asChild>
          <Button
            variant="minimal"
            size="icon-3xs"
            onClick={(e) => e.stopPropagation()}
            className="text-light-slate hover:text-foreground"
          >
            <MoreHorizontal className="size-4" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" className="w-52">
          {onEditInOllie && (
            <DropdownMenuItem onClick={run(onEditInOllie)}>
              <Pencil className="mr-2 size-4" />
              Edit in Ollie
            </DropdownMenuItem>
          )}
          {viewId && version && (
            <ViewVersionHistory
              viewId={viewId}
              version={version}
              onSelect={(selected) => {
                setOpen(false);
                versionSwitch.setPendingVersion(selected);
              }}
            />
          )}
          {onRefresh && (
            <DropdownMenuItem onClick={run(onRefresh)}>
              <RefreshCw className="mr-2 size-4" />
              Refresh
            </DropdownMenuItem>
          )}
          {(onEditInOllie || onRefresh || (viewId && version)) && (
            <DropdownMenuSeparator />
          )}
          <DropdownMenuItem
            onClick={run(() => duplicateWidget(sectionId, widgetId))}
          >
            <Copy className="mr-2 size-4" />
            Duplicate
          </DropdownMenuItem>
          {onDuplicateInOllie && (
            <DropdownMenuItem onClick={run(onDuplicateInOllie)}>
              <Copy className="mr-2 size-4" />
              Duplicate in Ollie
            </DropdownMenuItem>
          )}
          {otherSections.length > 0 && (
            <DropdownMenuSub>
              <DropdownMenuSubTrigger>
                <ArrowUpDown className="mr-2 size-4" />
                Move to section
              </DropdownMenuSubTrigger>
              <DropdownMenuSubContent>
                {otherSections.map((section) => (
                  <DropdownMenuItem
                    key={section.id}
                    onClick={run(() =>
                      moveWidget(sectionId, section.id, widgetId),
                    )}
                  >
                    {section.title}
                  </DropdownMenuItem>
                ))}
              </DropdownMenuSubContent>
            </DropdownMenuSub>
          )}
          <DropdownMenuSeparator />
          <DropdownMenuItem
            variant="destructive"
            onClick={run(() => setDeleteDialogOpen(true))}
          >
            <Trash className="mr-2 size-4" />
            Remove
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>

      <ConfirmDialog
        open={versionSwitch.pendingVersion !== null}
        setOpen={(isOpen) => !isOpen && versionSwitch.setPendingVersion(null)}
        onConfirm={versionSwitch.confirm}
        title={`Switch to version ${versionSwitch.pendingVersion}?`}
        description="The widget will show this version of the view. Every version stays in the history, so you can switch back."
        confirmText="Switch version"
      />

      <ConfirmDialog
        open={deleteDialogOpen}
        setOpen={setDeleteDialogOpen}
        onConfirm={handleRemove}
        title="Remove widget?"
        description="Are you sure you want to remove this widget? This action cannot be undone."
        confirmText={`Remove ${widgetTitle}`}
        confirmButtonVariant="destructive"
      />
    </>
  );
};

export default ViewWidgetActionsMenu;
