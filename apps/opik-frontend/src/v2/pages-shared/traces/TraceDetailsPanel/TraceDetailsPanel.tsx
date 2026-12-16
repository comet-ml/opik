import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { keepPreviousData } from "@tanstack/react-query";
import { AxiosError } from "axios";
import { BooleanParam, JsonParam, useQueryParam } from "use-query-params";
import find from "lodash/find";
import isBoolean from "lodash/isBoolean";
import isFunction from "lodash/isFunction";
import useLocalStorageState from "use-local-storage-state";

import { OnChangeFn } from "@/types/shared";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/ui/dialog";
import {
  ResizableHandle,
  ResizablePanel,
  ResizablePanelGroup,
} from "@/ui/resizable";
import useTraceById from "@/api/traces/useTraceById";
import { Skeleton } from "@/ui/skeleton";
import TraceDataViewer from "./TraceDataViewer/TraceDataViewer";
import TraceTreeViewer from "./TraceTreeViewer/TraceTreeViewer";
import TraceAIViewer from "./TraceAIViewer/TraceAIViewer";
import AnnotatePanel from "./AnnotatePanel/AnnotatePanel";
import AgentGraphHeader from "./AgentGraphHeader";
import ClickableAgentGraph from "./ClickableAgentGraph";
import NoData from "@/shared/NoData/NoData";
import { BASE_TRACE_DATA_TYPE, Span } from "@/types/traces";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import useLazySpansList from "@/api/traces/useLazySpansList";
import {
  DetailsActionSection,
  useDetailsActionSectionState,
} from "@/v2/pages-shared/traces/DetailsActionSection";
import useTreeDetailsStore from "@/v2/pages-shared/traces/TraceDetailsPanel/TreeDetailsStore";
import TraceDetailsActionsPanel from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceDetailsActionsPanel";
import {
  TraceTreeToolbar,
  TraceDataToolbar,
} from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceDetailsToolbar";
import {
  SELECTED_TREE_DATABLOCKS_KEY,
  SELECTED_TREE_DATABLOCKS_DEFAULT_VALUE,
} from "@/v2/pages-shared/traces/TraceDetailsPanel/treeConfig";
import get from "lodash/get";
import {
  METADATA_AGENT_GRAPH_KEY,
  TRACE_TYPE_FOR_TREE,
} from "@/constants/traces";
import { usePermissions } from "@/contexts/PermissionsContext";
import { useVisibleSpans } from "@/v2/pages-shared/traces/hiddenSpans";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import McpHintRail from "@/v2/pages-shared/traces/TraceDetailsPanel/McpHint/McpHintRail";
import useMcpInstallMode from "@/v2/pages-shared/traces/TraceDetailsPanel/McpHint/useMcpInstallMode";
import { McpHintTarget } from "@/v2/pages-shared/traces/TraceDetailsPanel/McpHint/types";

const MAX_SPANS_LOAD_SIZE = 15000;
const EMPTY_FILTERS: unknown[] = [];

const TREE_ROW_INDENTS = [
  0, 20, 20, 40, 20, 40, 60, 20, 40, 20, 40, 60,
] as const;

const TraceTreeSkeleton: React.FC = () => (
  <div className="flex size-full flex-col gap-2 overflow-hidden p-4">
    {TREE_ROW_INDENTS.map((indent, i) => (
      <div
        key={i}
        className="flex items-center gap-1"
        style={{ paddingLeft: indent }}
      >
        <Skeleton className="size-4 shrink-0" />
        <Skeleton className="h-4 flex-1" />
      </div>
    ))}
  </div>
);

const TraceDataSkeleton: React.FC = () => (
  <div className="flex flex-col gap-4 p-4">
    <div className="flex flex-col gap-2">
      <Skeleton className="h-6 w-full max-w-screen-sm" />
      <div className="flex gap-2">
        <Skeleton className="h-6 w-[72px]" />
        <Skeleton className="h-6 w-[72px]" />
        <Skeleton className="h-6 w-[72px]" />
      </div>
    </div>
    <div className="flex flex-col gap-2">
      <Skeleton className="h-9 w-full" />
      <Skeleton className="h-40 w-full" />
      <Skeleton className="h-60 w-full" />
    </div>
  </div>
);

export type TraceDetailsPanelProps = {
  projectId?: string;
  traceId: string;
  spanId: string;
  setSpanId: OnChangeFn<string | null | undefined>;
  setThreadId?: OnChangeFn<string | null | undefined>;
  hasPreviousRow?: boolean;
  hasNextRow?: boolean;
  open: boolean;
  onClose: () => void;
  onRowChange?: (shift: number) => void;
  container?: HTMLElement | null;
  refetchInterval?: number | false;
  hideAnnotateActions?: boolean;
  /** Opt-in: the MCP hint ships on the Logs page only. */
  showMcpHint?: boolean;
};

const TraceDetailsPanel: React.FunctionComponent<TraceDetailsPanelProps> = ({
  projectId: externalProjectId,
  traceId,
  spanId,
  setSpanId,
  setThreadId,
  hasPreviousRow,
  hasNextRow,
  onClose,
  open,
  onRowChange,
  container,
  refetchInterval,
  hideAnnotateActions,
  showMcpHint,
}) => {
  const [activeSection, setActiveSection] =
    useDetailsActionSectionState("lastSection");
  const { flattenedTree, expandToRow } = useTreeDetailsStore();
  const [isGraphCollapsed = false, setIsGraphCollapsed] = useQueryParam(
    `trace_panel_graph_collapsed`,
    BooleanParam,
    { updateType: "replaceIn" },
  );
  const [isGraphFullscreen, setIsGraphFullscreen] = useState(false);
  // Scoped to a node, not a bare boolean: the section is one component reused
  // across the tree, so a flag would read as open on a node nobody opened.
  const [errorOpenFor, setErrorOpenFor] = useState<string | null>(null);
  // Opening the error is the ask and it stands, so this outlives a collapse.
  const [hintShownFor, setHintShownFor] = useState<string | null>(null);
  const mcpInstallMode = useMcpInstallMode();

  const [search = undefined, setSearch] = useQueryParam(
    `trace_panel_search`,
    JsonParam,
    {
      updateType: "replaceIn",
    },
  );

  const [filters = EMPTY_FILTERS, setFilters] = useQueryParam(
    `trace_panel_filters`,
    JsonParam,
    {
      updateType: "replaceIn",
    },
  );

  const [treeConfig, setTreeConfig] = useLocalStorageState(
    SELECTED_TREE_DATABLOCKS_KEY,
    {
      defaultValue: SELECTED_TREE_DATABLOCKS_DEFAULT_VALUE,
    },
  );

  const {
    permissions: { canAnnotateTraceSpanThread },
  } = usePermissions();

  const {
    data: trace,
    isPending: isTracePending,
    error: traceError,
  } = useTraceById(
    {
      traceId,
      stripAttachments: true,
    },
    {
      placeholderData: keepPreviousData,
      enabled: Boolean(traceId),
      refetchInterval,
    },
  );

  // Spans can be ingested without their trace: the panel then shows the spans
  // logged with this trace id, without any trace data.
  const isTraceMissing =
    traceError instanceof AxiosError && traceError.response?.status === 404;

  const projectId = externalProjectId || trace?.project_id || "";

  const {
    query: { data: spansData, isPending: isSpansPending },
    isLazyLoading: isSpansLazyLoading,
  } = useLazySpansList(
    {
      traceId,
      projectId,
      page: 1,
      size: MAX_SPANS_LOAD_SIZE,
      stripAttachments: true,
    },
    {
      placeholderData: keepPreviousData,
      enabled: Boolean(traceId) && Boolean(projectId),
      refetchInterval,
    },
  );

  const agentGraphData = get(
    trace,
    ["metadata", METADATA_AGENT_GRAPH_KEY],
    null,
  );
  const handleRowSelect = useCallback(
    (id: string) => setSpanId(id === traceId ? "" : id),
    [setSpanId, traceId],
  );

  const handleGraphRowSelect = useCallback(
    (id: string) => {
      expandToRow(id);
      setIsGraphFullscreen(false);
      handleRowSelect(id);
    },
    [expandToRow, handleRowSelect],
  );

  const dataToView = useMemo(() => {
    return spanId
      ? (find(spansData?.content || [], (span: Span) => span.id === spanId) ??
          trace)
      : trace;
  }, [spanId, spansData?.content, trace]);

  const selectedRowId = spanId || traceId;

  const treeData = useMemo(() => {
    return [...(trace ? [trace] : []), ...(spansData?.content || [])];
  }, [spansData?.content, trace]);

  // The node being inspected. Switching it resets the hint.
  const mcpHintSubject = `${traceId}:${spanId}`;
  // Built from what is on screen, not from the id in the url: a span that is
  // not among the loaded ones leaves the viewer showing the trace, and the
  // prompt would otherwise name a span whose error nobody can see.
  const shownSpanId =
    dataToView && dataToView.id !== traceId ? dataToView.id : "";
  const mcpHintTarget = useMemo<McpHintTarget>(
    () => ({
      traceId,
      spanId: shownSpanId || undefined,
      projectId,
      entityType: shownSpanId ? "span" : "trace",
    }),
    [traceId, projectId, shownSpanId],
  );

  const isErrorOpen = errorOpenFor === mcpHintSubject;
  const isHintVisible = hintShownFor === mcpHintSubject;

  // The panel stays mounted when it closes, so without this it would reopen on
  // the same node with the error expanded and the hint already shown.
  //
  // The one effect here that is not an action in disguise: `open` belongs to
  // the caller, and the panel has three close paths into it — its own chrome,
  // the keyboard, and the caller clearing the id — so there is no single
  // handler to hang this on. The alternative is moving both values into
  // something that unmounts with the sheet, which is how they used to drift.
  // Which nodes have already had their impression counted, for this opening of
  // the panel. State would re-render for nothing; the render reads
  // `hintShownFor` instead.
  const shownHintsRef = useRef<Set<string>>(new Set());
  useEffect(() => {
    if (open) return;
    setErrorOpenFor(null);
    setHintShownFor(null);
    shownHintsRef.current.clear();
  }, [open]);

  const handleErrorExpandedChange = useCallback(
    (expanded: boolean) => {
      setErrorOpenFor(expanded ? mcpHintSubject : null);
      if (!expanded) return;

      // Emitted here, not from the shared error section: only this knows the
      // hint is switched on, and the funnel must not count surfaces without it.
      const properties = {
        entity_type: mcpHintTarget.entityType,
        install_mode: mcpInstallMode,
      };
      trackEvent(OpikEvent.TRACE_ERROR_EXPANDED, properties);

      // One impression per node for as long as the panel is open. The hint
      // stays through a collapse, and A -> B -> A is the same button coming
      // back into view rather than a second showing of it.
      if (!showMcpHint || shownHintsRef.current.has(mcpHintSubject)) return;
      shownHintsRef.current.add(mcpHintSubject);
      setHintShownFor(mcpHintSubject);
      trackEvent(OpikEvent.MCP_HINT_SHOWN, properties);
    },
    [mcpHintSubject, mcpHintTarget.entityType, mcpInstallMode, showMcpHint],
  );

  const spanCount = spansData?.content?.length ?? 0;

  const allSpans = useMemo(
    () => spansData?.content ?? [],
    [spansData?.content],
  );
  const displayedSpans = useVisibleSpans(allSpans);
  // Past the panel's span cap the list is partial, so the cost card loads the trace's costed spans itself.
  // That query returns only spans with a cost, so on these traces the No price chip and the unpriced list
  // don't show (a known limit).
  const costSpans =
    spansData && spansData.total <= spansData.content.length
      ? allSpans
      : undefined;

  const traceType: BASE_TRACE_DATA_TYPE | undefined = trace
    ? TRACE_TYPE_FOR_TREE
    : undefined;

  const horizontalNavigation = useMemo(
    () =>
      isBoolean(hasNextRow) &&
      isBoolean(hasPreviousRow) &&
      isFunction(onRowChange)
        ? {
            onChange: onRowChange,
            hasNext: hasNextRow,
            hasPrevious: hasPreviousRow,
          }
        : undefined,
    [hasNextRow, hasPreviousRow, onRowChange],
  );

  const verticalNavigation = useMemo(() => {
    const index = flattenedTree.findIndex((node) => node.id === selectedRowId);
    const nextRowId = index !== -1 ? flattenedTree[index + 1]?.id : undefined;
    const previousRowId = index > 0 ? flattenedTree[index - 1]?.id : undefined;

    return {
      onChange: (shift: 1 | -1) => {
        const rowId = shift > 0 ? nextRowId : previousRowId;
        if (rowId) handleRowSelect(rowId);
      },
      hasNext: Boolean(nextRowId),
      hasPrevious: Boolean(previousRowId),
      nextTooltip: "Next span",
      previousTooltip: "Previous span",
    };
  }, [selectedRowId, handleRowSelect, flattenedTree]);

  const handleTraceDelete = useCallback(() => {
    if (hasPreviousRow && onRowChange) {
      onRowChange(-1);
    } else if (hasNextRow && onRowChange) {
      onRowChange(1);
    } else {
      onClose();
    }
  }, [hasPreviousRow, hasNextRow, onRowChange, onClose]);

  const renderContent = () => {
    // The spans query only runs once a project is known, which a missing trace
    // cannot provide.
    const isLoading = isTracePending || (Boolean(projectId) && isSpansPending);

    const hasContent = isTraceMissing
      ? Boolean(spansData?.content?.length)
      : Boolean(dataToView && trace);

    if (!isLoading && !hasContent) {
      return <NoData />;
    }

    // The missing trace's root is selected: there is no data to show.
    const isMissingTraceSelected = !isLoading && !dataToView && isTraceMissing;

    const treeViewer =
      isLoading || (!trace && !isTraceMissing) ? (
        <TraceTreeSkeleton />
      ) : (
        <TraceTreeViewer
          traceId={traceId}
          trace={trace}
          spans={displayedSpans}
          rowId={selectedRowId}
          onSelectRow={handleRowSelect}
          search={search}
          filters={filters}
          config={treeConfig}
        />
      );

    const isAnnotating =
      activeSection === DetailsActionSection.Annotate ||
      activeSection === DetailsActionSection.Annotations ||
      activeSection === DetailsActionSection.Comments;

    // The section is kept in the url, so it can carry over from another trace.
    const isAssistantOnMissingTrace =
      isTraceMissing && activeSection === DetailsActionSection.AIAssistants;

    const showAgentGraph = !isLoading && Boolean(agentGraphData);

    return (
      <div className="relative size-full">
        <ResizablePanelGroup direction="horizontal" autoSaveId="trace-sidebar">
          <ResizablePanel id="tree-viewer" defaultSize={40} minSize={20}>
            <div className="flex size-full flex-col">
              <TraceTreeToolbar
                spanCount={spanCount}
                search={search}
                setSearch={setSearch}
                filters={filters}
                setFilters={setFilters}
                isSpansLazyLoading={isSpansLazyLoading || isLoading}
                treeData={treeData}
                config={treeConfig}
                setConfig={setTreeConfig}
              />
              {showAgentGraph && !isGraphCollapsed ? (
                <ResizablePanelGroup
                  direction="vertical"
                  autoSaveId="trace-tree-graph"
                  className="flex-auto"
                >
                  <ResizablePanel
                    id="tree-content"
                    defaultSize={60}
                    minSize={20}
                  >
                    <div className="size-full overflow-hidden">
                      {treeViewer}
                    </div>
                  </ResizablePanel>
                  <ResizableHandle />
                  <ResizablePanel
                    id="agent-graph"
                    defaultSize={40}
                    minSize={15}
                  >
                    <div className="flex size-full flex-col overflow-hidden">
                      <AgentGraphHeader
                        isCollapsed={false}
                        onToggleCollapse={() => setIsGraphCollapsed(true)}
                        onFullscreen={() => setIsGraphFullscreen(true)}
                        border="bottom"
                      />
                      <div className="flex-auto overflow-hidden p-2">
                        <ClickableAgentGraph
                          data={agentGraphData}
                          treeData={treeData}
                          rowId={spanId || traceId}
                          onSelectRow={handleGraphRowSelect}
                        />
                      </div>
                    </div>
                  </ResizablePanel>
                </ResizablePanelGroup>
              ) : (
                <>
                  <div className="relative flex-auto overflow-hidden">
                    {treeViewer}
                  </div>
                  {showAgentGraph && (
                    <AgentGraphHeader
                      isCollapsed
                      onToggleCollapse={() => setIsGraphCollapsed(false)}
                      onFullscreen={() => setIsGraphFullscreen(true)}
                      border="top"
                    />
                  )}
                </>
              )}
            </div>
          </ResizablePanel>
          <ResizableHandle />
          <ResizablePanel id="data-viewer" defaultSize={60} minSize={30}>
            <div className="flex size-full flex-col">
              {!isMissingTraceSelected && (
                <TraceDataToolbar
                  dataToView={dataToView}
                  setActiveSection={setActiveSection}
                  isLoading={isLoading}
                  hideAnnotateActions={hideAnnotateActions}
                />
              )}
              <div className="relative flex-auto overflow-hidden">
                {isMissingTraceSelected ? (
                  <NoData
                    message="No trace was received for this trace ID. Select a span to see its details."
                    icon={null}
                  />
                ) : isLoading || !dataToView ? (
                  <TraceDataSkeleton />
                ) : (
                  <TraceDataViewer
                    data={dataToView}
                    projectId={projectId}
                    spanId={spanId}
                    traceId={traceId}
                    setActiveSection={setActiveSection}
                    isSpansLazyLoading={isSpansLazyLoading}
                    search={search}
                    spans={costSpans}
                    isErrorExpanded={showMcpHint ? isErrorOpen : undefined}
                    onErrorExpandedChange={
                      showMcpHint ? handleErrorExpandedChange : undefined
                    }
                    headerSlot={
                      showMcpHint ? (
                        <McpHintRail
                          isVisible={isHintVisible}
                          target={mcpHintTarget}
                        />
                      ) : undefined
                    }
                  />
                )}
              </div>
            </div>
          </ResizablePanel>
          {!isLoading &&
            Boolean(activeSection) &&
            (canAnnotateTraceSpanThread || !isAnnotating) &&
            !isAssistantOnMissingTrace && (
              <>
                <ResizableHandle />
                <ResizablePanel
                  id="last-section-viewer"
                  defaultSize={40}
                  minSize={30}
                >
                  {isAnnotating && dataToView && (
                    <AnnotatePanel
                      data={dataToView}
                      traceId={traceId}
                      projectId={projectId}
                      activeSection={activeSection}
                      setActiveSection={setActiveSection}
                    />
                  )}
                  {activeSection === DetailsActionSection.AIAssistants && (
                    <TraceAIViewer
                      traceId={traceId}
                      activeSection={activeSection}
                      setActiveSection={setActiveSection}
                      spans={spansData?.content}
                    />
                  )}
                </ResizablePanel>
              </>
            )}
        </ResizablePanelGroup>
        {agentGraphData && (
          <Dialog open={isGraphFullscreen} onOpenChange={setIsGraphFullscreen}>
            <DialogContent
              className="size-full max-h-[90vh] max-w-[90vw]"
              onEscapeKeyDown={(e) => e.stopPropagation()}
              onOpenAutoFocus={(e) => e.preventDefault()}
            >
              <DialogHeader>
                <DialogTitle>Agent graph</DialogTitle>
              </DialogHeader>
              <div className="flex-auto overflow-hidden">
                <ClickableAgentGraph
                  data={agentGraphData}
                  treeData={treeData}
                  rowId={spanId || traceId}
                  onSelectRow={handleGraphRowSelect}
                />
              </div>
            </DialogContent>
          </Dialog>
        )}
      </div>
    );
  };

  return (
    <ResizableSidePanel
      panelId="traces"
      entity="trace"
      open={open}
      header={
        <TraceDetailsActionsPanel
          traceId={traceId}
          spanId={spanId}
          traceName={trace?.name}
          isTraceMissing={isTraceMissing}
          traceType={traceType}
          threadId={trace?.thread_id}
          setThreadId={setThreadId}
          projectId={projectId}
          onDelete={handleTraceDelete}
          onClose={onClose}
          treeData={treeData}
          setActiveSection={setActiveSection}
          horizontalNavigation={horizontalNavigation}
        />
      }
      onClose={onClose}
      ignoreHotkeys={isGraphFullscreen}
      horizontalNavigation={horizontalNavigation}
      verticalNavigation={verticalNavigation}
      minWidth={700}
      container={container}
    >
      {renderContent()}
    </ResizableSidePanel>
  );
};

export default TraceDetailsPanel;
