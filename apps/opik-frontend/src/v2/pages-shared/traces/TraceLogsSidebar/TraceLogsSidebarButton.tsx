import React, { useCallback } from "react";
import { ArrowUpRight, ListTree } from "lucide-react";

import { cn } from "@/lib/utils";
import { Tag, type TagTextSize } from "@/ui/tag";
import { Button } from "@/ui/button";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import TraceLogsSidebar from "./TraceLogsSidebar";
import { TraceLogsViewConfig } from "@/v2/pages-shared/traces/TraceLogsView/TraceLogsView";
import { useTraceLogsSidebarControls } from "./useTraceLogsSidebarControls";
import { LOGS_SOURCE } from "@/types/traces";
import { Filter } from "@/types/filters";
import { DateRangePreset } from "@/shared/DateRangeSelect";

type TraceLogsSidebarButtonProps = {
  projectId: string;
  logsSource?: LOGS_SOURCE;
  sourceFilters?: Filter[];
  // When true, sourceFilters become a locked scope: applied to the query but not user-editable or
  // removable via the filter bar (e.g. the per-evaluator Evaluation traces sidebar). scopeLabel is
  // shown as a read-only indicator of what the view is locked to.
  lockScope?: boolean;
  scopeLabel?: string;
  // "tag": green icon + label transparent tag. "nav": bordered nav pill with a
  // trailing arrow (matches the sibling dataset NavigationTag). "icon": icon-only.
  // "link": underlined table link with a trailing arrow.
  variant?: "tag" | "nav" | "icon" | "link";
  textSize?: TagTextSize;
  title?: string;
  label?: string;
  viewConfig?: TraceLogsViewConfig;
  // When false, render only the trigger and let a single page-level <TraceLogsSidebar /> handle
  // display. Used by per-row triggers (e.g. the online-evaluation rules table) so the sidebar is
  // mounted once for the page instead of once per row (which would race on the shared tls_* state).
  renderSidebar?: boolean;
  stopClickPropagation?: boolean;
  // Date range the view opens on, overriding the range it last kept.
  dateRange?: DateRangePreset;
  onOpen?: () => void;
  // Applied to the "link" trigger, for hosts whose link sits in denser text.
  className?: string;
};

const TraceLogsSidebarButton: React.FunctionComponent<
  TraceLogsSidebarButtonProps
> = ({
  projectId,
  logsSource,
  sourceFilters,
  lockScope = false,
  scopeLabel,
  variant = "tag",
  textSize = "s",
  title,
  label = "Go to logs",
  viewConfig,
  renderSidebar = true,
  stopClickPropagation = false,
  dateRange,
  onOpen,
  className,
}) => {
  const { open, openSidebar, closeSidebar } = useTraceLogsSidebarControls();

  const handleOpen = useCallback(
    (event: React.MouseEvent) => {
      if (stopClickPropagation) event.stopPropagation();
      openSidebar(
        sourceFilters,
        lockScope ? { locked: true, label: scopeLabel } : undefined,
        dateRange,
      );
      onOpen?.();
    },
    [
      openSidebar,
      sourceFilters,
      lockScope,
      scopeLabel,
      stopClickPropagation,
      dateRange,
      onOpen,
    ],
  );

  const labelClassName = cn(
    "truncate",
    textSize === "xs" ? "comet-body-xs-accented" : "comet-body-s-accented",
  );

  const trigger =
    variant === "link" ? (
      <Button
        variant="tableLink"
        size="sm"
        className={className}
        onClick={handleOpen}
      >
        <span>{label}</span>
        <ArrowUpRight className="ml-1 size-3.5 shrink-0" />
      </Button>
    ) : variant === "icon" ? (
      <TooltipWrapper content={label}>
        <Button
          data-testid="playground-logs-sidebar-button"
          variant="outline"
          size="icon-2xs"
          onClick={handleOpen}
        >
          <ListTree />
        </Button>
      </TooltipWrapper>
    ) : variant === "nav" ? (
      <TooltipWrapper content={label}>
        <Tag
          size="md"
          variant="transparent"
          className="flex shrink-0 cursor-pointer items-center gap-1 rounded-md hover:bg-primary-foreground hover:text-foreground active:bg-primary-100 active:text-foreground"
          onClick={handleOpen}
        >
          <div className={cn(labelClassName, "text-foreground")}>{label}</div>
          <ArrowUpRight className="size-3 shrink-0 text-foreground" />
        </Tag>
      </TooltipWrapper>
    ) : (
      <TooltipWrapper content={label}>
        <Tag
          size="md"
          variant="transparent"
          className="flex shrink-0 cursor-pointer items-center gap-1 hover:bg-primary-foreground hover:text-foreground active:bg-primary-100 active:text-foreground"
          onClick={handleOpen}
        >
          <ListTree
            className="size-3 shrink-0"
            style={{ color: "var(--color-green)" }}
          />
          <div className={cn(labelClassName, "text-muted-slate")}>{label}</div>
        </Tag>
      </TooltipWrapper>
    );

  return (
    <>
      {trigger}
      {renderSidebar && (
        <TraceLogsSidebar
          open={open}
          onClose={closeSidebar}
          projectId={projectId}
          logsSource={logsSource}
          title={title}
          viewConfig={viewConfig}
        />
      )}
    </>
  );
};

export default TraceLogsSidebarButton;
