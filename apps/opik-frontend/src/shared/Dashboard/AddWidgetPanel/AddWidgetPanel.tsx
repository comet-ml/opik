import React, { useCallback, useEffect, useRef, useState } from "react";
import { ChevronLeft } from "lucide-react";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import ResizableSidePanelTopBar from "@/shared/ResizableSidePanel/ResizableSidePanelTopBar";
import { Button } from "@/ui/button";
import {
  useDashboardStore,
  selectWidgetResolver,
  selectSetPreviewWidget,
  selectRuntimeConfig,
} from "@/store/DashboardStore";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import OllieIcon from "@/icons/ollie-owl.svg?react";
import useAskOllieForWidget from "@/shared/Dashboard/useAskOllieForWidget";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { usePermissions } from "@/contexts/PermissionsContext";
import { applyWidgetPermissions } from "@/lib/dashboard/permissions";
import { createDefaultWidgetConfig } from "@/lib/dashboard/utils";
import { cn } from "@/lib/utils";
import {
  AddWidgetPanelProps,
  DashboardWidget,
  WidgetEditorHandle,
} from "@/types/dashboard";
import WidgetConfigPreview from "./WidgetConfigPreview";
import {
  WIDGET_CATALOGUE,
  WIDGET_CATALOGUE_GROUPS,
  WidgetCatalogueEntry,
} from "./widgetCatalogue";

const DEFAULT_PREVIEW_HEIGHT = 280;
const MIN_PREVIEW_HEIGHT = 120;
const MAX_PREVIEW_SHARE = 0.7;

type Step = "pick" | "configure";

const AddWidgetPanel: React.FunctionComponent<AddWidgetPanelProps> = ({
  open,
  onOpenChange,
  sectionId,
  widgetId,
  onSave,
}) => {
  const isEditMode = !!widgetId;
  const editorRef = useRef<WidgetEditorHandle>(null);
  const bodyRef = useRef<HTMLDivElement>(null);
  const [step, setStep] = useState<Step>("pick");
  const [entry, setEntry] = useState<WidgetCatalogueEntry | null>(null);
  const [previewHeight, setPreviewHeight] = useState(DEFAULT_PREVIEW_HEIGHT);

  const widgetResolver = useDashboardStore(selectWidgetResolver);
  const getWidgetById = useDashboardStore((state) => state.getWidgetById);
  const previewWidget = useDashboardStore((state) => state.previewWidget);
  const setPreviewWidget = useDashboardStore(selectSetPreviewWidget);
  const { permissions } = usePermissions();
  const { isOllieAvailable, askOllie } = useAskOllieForWidget();

  const EditorComponent =
    previewWidget?.type && widgetResolver
      ? widgetResolver(previewWidget.type)?.Editor || null
      : null;

  useEffect(() => {
    if (!open) {
      setPreviewWidget(null);
      return;
    }

    setEntry(null);
    if (isEditMode && widgetId) {
      const widget = getWidgetById(sectionId, widgetId);
      if (widget) setPreviewWidget(widget);
      setStep("configure");
    } else {
      setPreviewWidget(null);
      setStep("pick");
    }
  }, [open, isEditMode, widgetId, sectionId, getWidgetById, setPreviewWidget]);

  const handlePick = (picked: WidgetCatalogueEntry) => {
    const widget = createDefaultWidgetConfig(picked.type, widgetResolver);
    const config = picked.chartType
      ? { ...widget.config, chartType: picked.chartType }
      : widget.config;
    const generatedTitle = widgetResolver
      ? widgetResolver(picked.type).calculateTitle(config)
      : widget.generatedTitle;

    setEntry(picked);
    setPreviewWidget({
      ...widget,
      config,
      generatedTitle,
      id: "preview",
    } as DashboardWidget);
    setStep("configure");
  };

  const handleBack = () => {
    setPreviewWidget(null);
    setEntry(null);
    setStep("pick");
  };

  const handleSave = async () => {
    if (!previewWidget) return;
    const isValid = await editorRef.current?.submit();
    if (isValid) {
      onSave(previewWidget);
      if (!isEditMode) {
        const runtimeConfig = selectRuntimeConfig(useDashboardStore.getState());
        trackEvent(OpikEvent.DASHBOARD_WIDGET_ADDED, {
          widget_type: previewWidget.type,
          chart_type: (previewWidget.config as { chartType?: string })
            .chartType,
          catalogue_group: entry?.group,
          dashboard_id: runtimeConfig.dashboardId,
          dashboard_scope: runtimeConfig.dashboardScope,
          project_id: runtimeConfig.projectIds?.[0],
        });
      }
      onOpenChange(false);
    }
  };

  const handleAskOllie = () => {
    onOpenChange(false);
    askOllie("add_widget_panel", sectionId);
  };

  const startResize = useCallback((event: React.MouseEvent) => {
    event.preventDefault();
    const body = bodyRef.current;
    if (!body) return;
    const top = body.getBoundingClientRect().top;
    const maxHeight = body.clientHeight * MAX_PREVIEW_SHARE;

    const onMove = (moveEvent: MouseEvent) => {
      const next = moveEvent.clientY - top;
      setPreviewHeight(Math.min(maxHeight, Math.max(MIN_PREVIEW_HEIGHT, next)));
    };
    const onUp = () => {
      document.removeEventListener("mousemove", onMove);
      document.removeEventListener("mouseup", onUp);
      document.body.style.userSelect = "";
    };
    document.body.style.userSelect = "none";
    document.addEventListener("mousemove", onMove);
    document.addEventListener("mouseup", onUp);
  }, []);

  const title = isEditMode
    ? "Edit widget"
    : step === "configure" && entry
      ? `Configure ${entry.label.toLowerCase()}`
      : "Add widget";

  const renderTag = (
    Icon: React.ComponentType<{ className?: string }>,
    className: string,
  ) => (
    <span
      className={cn(
        "flex size-4 shrink-0 items-center justify-center rounded-md",
        className,
      )}
    >
      <Icon className="size-3 text-foreground" />
    </span>
  );

  const renderCatalogue = () => (
    <div className="flex min-h-0 flex-1 flex-col overflow-y-auto px-5 py-3">
      <div className="flex flex-col gap-2 py-2">
        {isOllieAvailable && (
          <>
            <div className="pb-2">
              <button
                type="button"
                onClick={handleAskOllie}
                className="flex w-full flex-col gap-0.5 rounded-sm border border-[var(--color-ollie)] bg-[color-mix(in_srgb,var(--color-ollie)_5%,transparent)] p-2 text-left transition-colors hover:bg-[color-mix(in_srgb,var(--color-ollie)_10%,transparent)]"
              >
                <span className="flex h-[22px] items-center gap-1 px-0.5">
                  {renderTag(OllieIcon, "bg-[var(--color-ollie)]")}
                  <span className="comet-body-xs-accented text-foreground">
                    Ask Ollie
                  </span>
                </span>
                <span className="comet-body-xs px-1 text-muted-slate">
                  Describe what you want to see and Ollie will build it for you.
                </span>
              </button>
            </div>
            <div className="comet-body-xs flex items-center gap-2.5 text-muted-gray">
              <span className="h-px flex-1 bg-border" />
              or pick a chart type
              <span className="h-px flex-1 bg-border" />
            </div>
          </>
        )}
        <div className="flex flex-col gap-4">
          {WIDGET_CATALOGUE_GROUPS.map((group) => (
            <div key={group} className="flex flex-col gap-1">
              <div className="comet-body-s-accented px-0.5 pb-0.5 text-foreground">
                {group}
              </div>
              <div className="grid grid-cols-[repeat(auto-fill,minmax(220px,1fr))] gap-2">
                {WIDGET_CATALOGUE.filter((item) => item.group === group).map(
                  (item) => {
                    const { metadata } = widgetResolver
                      ? applyWidgetPermissions(
                          widgetResolver(item.type),
                          item.type,
                          permissions,
                        )
                      : { metadata: { disabled: false, disabledTooltip: "" } };

                    const card = (
                      <button
                        type="button"
                        aria-label={`${group} ${item.label}`}
                        disabled={metadata.disabled}
                        onClick={() => handlePick(item)}
                        className="flex size-full flex-col gap-0.5 rounded-sm border border-border bg-background p-2 text-left transition-colors hover:border-primary hover:bg-toggle-outline-active disabled:cursor-not-allowed disabled:opacity-50 disabled:hover:border-border disabled:hover:bg-background"
                      >
                        <span className="flex h-[22px] items-center gap-1 px-0.5">
                          {renderTag(item.icon, item.tagClassName)}
                          <span className="comet-body-xs-accented truncate text-foreground">
                            {item.label}
                          </span>
                        </span>
                        <span className="comet-body-xs px-1 text-muted-slate">
                          {item.description}
                        </span>
                      </button>
                    );

                    return metadata.disabled && metadata.disabledTooltip ? (
                      <TooltipWrapper
                        key={item.id}
                        content={metadata.disabledTooltip}
                      >
                        <span className="flex">{card}</span>
                      </TooltipWrapper>
                    ) : (
                      <React.Fragment key={item.id}>{card}</React.Fragment>
                    );
                  },
                )}
              </div>
            </div>
          ))}
        </div>
      </div>
    </div>
  );

  const renderConfigure = () => (
    <div ref={bodyRef} className="flex min-h-0 flex-1 flex-col">
      <div
        className="flex shrink-0 flex-col overflow-hidden bg-soft-background px-6 py-3"
        style={{ height: previewHeight }}
      >
        <WidgetConfigPreview />
      </div>
      <div
        role="separator"
        aria-orientation="horizontal"
        aria-label="Resize preview"
        onMouseDown={startResize}
        className="flex h-2.5 shrink-0 cursor-row-resize items-center justify-center border-y bg-background"
      >
        <span className="h-0.5 w-9 rounded bg-border" />
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-4">
        {EditorComponent && (
          <EditorComponent ref={editorRef} isEditing={isEditMode} />
        )}
      </div>
    </div>
  );

  return (
    <ResizableSidePanel
      panelId="dashboard-add-widget-panel"
      entity="widget"
      open={open}
      onClose={() => onOpenChange(false)}
      initialWidth={0.55}
      minWidth={560}
      ignoreHotkeys={step === "configure"}
      header={
        <ResizableSidePanelTopBar
          variant="info"
          title={title}
          onClose={() => onOpenChange(false)}
        />
      }
    >
      <div role="dialog" aria-label={title} className="flex size-full flex-col">
        {step === "pick" ? renderCatalogue() : renderConfigure()}
        <div className="flex shrink-0 items-center justify-between gap-2 border-t px-5 py-3">
          <div>
            {step === "configure" && !isEditMode && (
              <Button variant="outline" size="sm" onClick={handleBack}>
                <ChevronLeft className="mr-1 size-4" />
                Back
              </Button>
            )}
          </div>
          <div className="flex gap-2">
            <Button
              variant="outline"
              size="sm"
              onClick={() => onOpenChange(false)}
            >
              Cancel
            </Button>
            {step === "configure" && (
              <Button size="sm" onClick={handleSave} disabled={!previewWidget}>
                {isEditMode ? "Save changes" : "Add widget"}
              </Button>
            )}
          </div>
        </div>
      </div>
    </ResizableSidePanel>
  );
};

export default AddWidgetPanel;
