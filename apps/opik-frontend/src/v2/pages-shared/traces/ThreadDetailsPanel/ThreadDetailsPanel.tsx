import React, { useCallback, useMemo, useState } from "react";
import { useNavigate } from "@tanstack/react-router";
import {
  Calendar,
  Clock,
  Coins,
  Download,
  ArrowUpRight,
  Hash,
  MessagesSquare,
  MoreHorizontal,
  PenLine,
  Trash,
} from "lucide-react";
import FileSaver from "file-saver";
import { json2csv } from "json-2-csv";
import get from "lodash/get";
import isBoolean from "lodash/isBoolean";
import isFunction from "lodash/isFunction";
import isUndefined from "lodash/isUndefined";
import uniq from "lodash/uniq";

import {
  COLUMN_FEEDBACK_SCORES_ID,
  COLUMN_TYPE,
  OnChangeFn,
} from "@/types/shared";
import {
  mapRowDataForExport,
  TRACE_EXPORT_COLUMNS,
  THREAD_EXPORT_COLUMNS,
} from "@/lib/traces/exportUtils";
import { Trace } from "@/types/traces";
import { Filter } from "@/types/filters";
import { cn } from "@/lib/utils";
import { formatDate, formatDuration } from "@/lib/date";
import { formatCost } from "@/lib/money";
import CostBreakdownHoverCard from "@/shared/CostBreakdown/CostBreakdownHoverCard";
import { manageToolFilter } from "@/v2/pages-shared/traces/spanTypeFilter";
import CopyEntityActions from "@/v2/pages-shared/traces/CopyEntityActions/CopyEntityActions";
import useAppStore from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import NoData from "@/shared/NoData/NoData";
import ExpandableSearchInput from "@/shared/ExpandableSearchInput/ExpandableSearchInput";
import { Skeleton } from "@/ui/skeleton";
import FeedbackScoreHoverCard from "@/shared/FeedbackScoreTag/FeedbackScoreHoverCard";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import ResizableSidePanelTopBar from "@/shared/ResizableSidePanel/ResizableSidePanelTopBar";
import AnnotationQueuesNavigation from "@/v2/pages-shared/traces/AnnotationQueuesNavigation/AnnotationQueuesNavigation";
import ResizableSidePanelArrowNavigation from "@/shared/ResizableSidePanel/ResizableSidePanelArrowNavigation";
import { Button } from "@/ui/button";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import useThreadById from "@/api/traces/useThreadById";
import useTracesList from "@/api/traces/useTracesList";
import useThreadBatchDeleteMutation from "@/api/traces/useThreadBatchDeleteMutation";
import TraceMessages from "@/v2/pages-shared/traces/TraceMessages/TraceMessages";
import InternalTracesToggle from "@/v2/pages-shared/traces/InternalTracesToggle";
import {
  ONLY_INTERNAL_CALLS_MESSAGE,
  useVisibleTraces,
} from "@/v2/pages-shared/traces/hiddenSpans";
import { useObserveResizeNode } from "@/hooks/useObserveResizeNode";
import {
  ButtonLayoutSize,
  DetailsActionSection,
  DetailsActionSectionToggle,
  useDetailsActionSectionState,
} from "@/v2/pages-shared/traces/DetailsActionSection";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/ui/dropdown-menu";
import { toast } from "@/ui/use-toast";
import {
  ResizableHandle,
  ResizablePanel,
  ResizablePanelGroup,
} from "@/ui/resizable";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/ui/tabs";
import { Accordion } from "@/ui/accordion";
import { JsonParam, StringParam, useQueryParam } from "use-query-params";
import ThreadAnnotatePanel from "./ThreadAnnotatePanel";
import useThreadFeedbackScoreDeleteMutation from "@/api/traces/useThreadFeedbackScoreDeleteMutation";
import ThreadFeedbackScoresInfo from "./ThreadFeedbackScoresInfo";
import ThreadDetailsTags from "./ThreadDetailsTags";
import { traceMatchesSearch, useThreadSearch } from "./useThreadSearch";
import AddToDropdown from "@/v2/pages-shared/traces/AddToDropdown/AddToDropdown";
import ConfigurableFeedbackScoreTable from "../TraceDetailsPanel/TraceDataViewer/FeedbackScoreTable/ConfigurableFeedbackScoreTable";
import AttachmentsList from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceDataViewer/AttachmentsList";
import { MediaProvider } from "@/shared/PrettyLLMMessage/llmMessages";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { useThreadMedia } from "@/hooks/useThreadMedia";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { LOGS_TYPE } from "@/constants/traces";
import { useHotkeys } from "react-hotkeys-hook";

export type ThreadDetailsPanelProps = {
  projectId: string;
  projectName: string;
  threadId: string;
  traceId?: string;
  setTraceId: OnChangeFn<string | null | undefined>;
  hasPreviousRow?: boolean;
  hasNextRow?: boolean;
  open: boolean;
  onClose: () => void;
  onRowChange?: (shift: number) => void;
  container?: HTMLElement | null;
  hideAnnotateActions?: boolean;
};

const DEFAULT_TAB = "messages";
// The backend counts two messages (input + output) per trace in `number_of_messages`.
const MESSAGES_PER_TRACE = 2;
const NO_SEARCH_MATCHES_MESSAGE = "No messages match your search";

const ThreadHeaderSkeleton: React.FC = () => (
  <div className="flex flex-col gap-2">
    <div className="flex flex-wrap gap-2">
      <Skeleton className="h-5 w-40" />
      <Skeleton className="h-5 w-24" />
      <Skeleton className="h-5 w-16" />
      <Skeleton className="h-5 w-20" />
    </div>
    <div className="flex gap-2">
      <Skeleton className="h-6 w-[72px]" />
      <Skeleton className="h-6 w-[72px]" />
      <Skeleton className="h-6 w-[72px]" />
    </div>
  </div>
);

const MESSAGE_SKELETON_ROWS = [
  { align: "end", width: "55%", height: 56 },
  { align: "start", width: "80%", height: 96 },
  { align: "end", width: "45%", height: 56 },
  { align: "start", width: "75%", height: 160 },
  { align: "end", width: "60%", height: 56 },
  { align: "start", width: "70%", height: 128 },
] as const;

const ThreadMessagesSkeleton: React.FC = () => (
  <div className="flex flex-col gap-4 px-6 pt-2">
    {MESSAGE_SKELETON_ROWS.map((row, i) => (
      <div
        key={i}
        className={cn(
          "flex",
          row.align === "end" ? "justify-end" : "justify-start",
        )}
      >
        <Skeleton
          className="rounded-xl"
          style={{ width: row.width, height: row.height }}
        />
      </div>
    ))}
  </div>
);

const ThreadDetailsPanel: React.FC<ThreadDetailsPanelProps> = ({
  projectId,
  projectName,
  threadId,
  traceId,
  setTraceId,
  hasPreviousRow,
  hasNextRow,
  open,
  onClose,
  onRowChange,
  container,
  hideAnnotateActions,
}) => {
  const navigate = useNavigate();

  const {
    permissions: { canAnnotateTraceSpanThread, canDeleteTraces },
  } = usePermissions();

  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const [popupOpen, setPopupOpen] = useState<boolean>(false);
  const [height, setHeight] = useState<number>(0);
  const { ref } = useObserveResizeNode<HTMLDivElement>((node) => {
    const contentHeight = node.clientHeight;
    const headerHeight =
      node.querySelector('[data-panel-header="true"]')?.clientHeight || 0;
    const tabsHeight =
      node.querySelector('[data-panel-tabs="true"]')?.clientHeight || 0;
    const BOTTOM_PADDING = 16;
    setHeight(contentHeight - headerHeight - tabsHeight - BOTTOM_PADDING);
  });
  const [activeSection, setActiveSection] =
    useDetailsActionSectionState("lastThreadSection");

  const isExportEnabled = useIsFeatureEnabled(FeatureToggleKeys.EXPORT_ENABLED);

  const { mutate: threadFeedbackScoreDelete } =
    useThreadFeedbackScoreDeleteMutation();
  const [activeTab = DEFAULT_TAB, setActiveTab] = useQueryParam(
    "threadTab",
    StringParam,
    {
      updateType: "replaceIn",
    },
  );

  const [search = undefined, setSearch] = useQueryParam(
    "thread_panel_search",
    StringParam,
    {
      updateType: "replaceIn",
    },
  );

  const [, setTracePanelFilters] = useQueryParam(
    `trace_panel_filters`,
    JsonParam,
    {
      updateType: "replaceIn",
    },
  );

  const { data: thread, isPending: isThreadPending } = useThreadById(
    {
      threadId,
      projectId,
    },
    {
      enabled: Boolean(threadId),
    },
  );
  const threadFeedbackScores = thread?.feedback_scores ?? [];
  const threadComments = thread?.comments ?? [];
  const threadTags = thread?.tags ?? [];

  const rows = useMemo(() => (thread ? [thread] : []), [thread]);

  const currentActiveTab = activeTab!;

  const currentActiveSection = activeSection;

  const { data: tracesData, isPending: isTracesPending } = useTracesList(
    {
      filters: [
        {
          id: "",
          field: "thread_id",
          type: COLUMN_TYPE.string,
          operator: "=",
          value: threadId,
        },
      ],
      projectId,
      page: 1,
      size: 1000,
      truncate: false,
    },
    {
      enabled: Boolean(threadId),
    },
  );

  const { mutate } = useThreadBatchDeleteMutation();
  const traces: Trace[] = useMemo(
    () =>
      (tracesData?.content ?? []).sort((t1, t2) => t1.id.localeCompare(t2.id)),
    [tracesData],
  );

  // Internal traces (e.g. an integration's title-generation call) are not conversation
  // turns, so Messages hides them by default, the same way the trace tree hides spans.
  // The selected trace stays visible even when internal, so the panel can scroll to it.
  const visibleTraces = useVisibleTraces(traces, traceId);
  const hiddenTracesCount = traces.length - visibleTraces.length;

  // A whitespace-only search is no search, so the thread is not narrowed to turns that
  // have nothing to highlight.
  const searchTerm = search?.trim();

  // Like the trace tree search: the thread narrows to the turns that match.
  const searchedTraces = useMemo(
    () =>
      searchTerm
        ? visibleTraces.filter((trace) => traceMatchesSearch(trace, searchTerm))
        : visibleTraces,
    [visibleTraces, searchTerm],
  );

  const [messagesNode, setMessagesNode] = useState<HTMLDivElement | null>(null);
  const { findNext, findPrev } = useThreadSearch({
    container: messagesNode,
    search: searchTerm,
    traces: searchedTraces,
  });

  const handleSearchChange = useCallback(
    (value: string) => {
      setSearch(value);
      if (value) setActiveTab("messages");
    },
    [setSearch, setActiveTab],
  );

  const { media } = useThreadMedia(visibleTraces);

  const handleOpenTrace = useCallback(
    (id: string, shouldFilterToolCalls: boolean) => {
      setTracePanelFilters((previousFilters: Filter[] | null | undefined) =>
        manageToolFilter(previousFilters, shouldFilterToolCalls),
      );

      onClose();
      setTraceId(id);
    },
    [setTracePanelFilters, setTraceId, onClose],
  );

  const handleThreadDelete = useCallback(() => {
    onClose();
    mutate({
      ids: [threadId],
      projectId,
    });
  }, [onClose, mutate, threadId, projectId]);

  const handleDeleteFeedbackScore = (name: string, author?: string) => {
    threadFeedbackScoreDelete({
      names: [name],
      threadId,
      projectName,
      projectId,
      author,
    });
  };

  const exportColumns = useMemo(() => {
    const feedbackScoreNames = uniq(
      (thread?.feedback_scores ?? []).map(
        (score) => `${COLUMN_FEEDBACK_SCORES_ID}.${score.name}`,
      ),
    );

    return [...THREAD_EXPORT_COLUMNS, ...feedbackScoreNames];
  }, [thread]);

  const traceExportColumns = useMemo(() => {
    const feedbackScoreNames = uniq(
      traces.reduce<string[]>((acc, trace) => {
        return acc.concat(
          (trace.feedback_scores ?? []).map(
            (score) => `${COLUMN_FEEDBACK_SCORES_ID}.${score.name}`,
          ),
        );
      }, []),
    );

    return [...TRACE_EXPORT_COLUMNS, ...feedbackScoreNames];
  }, [traces]);

  const handleExportCSV = useCallback(async () => {
    try {
      if (!thread) return;

      const mappedData = await mapRowDataForExport([thread], exportColumns);
      const mappedTraces = await mapRowDataForExport(
        traces,
        traceExportColumns,
      );

      const dataWithConversationHistory = [
        {
          ...mappedData[0],
          conversation_history: JSON.stringify(mappedTraces),
        },
      ];

      const csv = json2csv(dataWithConversationHistory);
      const fileName = `${threadId}-thread.csv`;
      const blob = new Blob([csv], { type: "text/csv;charset=utf-8" });
      FileSaver.saveAs(blob, fileName);

      toast({
        title: "Export successful",
        description: "Exported thread to CSV",
      });
    } catch (error) {
      toast({
        title: "Export failed",
        description: get(error, "message", "Failed to export"),
        variant: "destructive",
      });
    }
  }, [thread, threadId, exportColumns, traces, traceExportColumns]);

  const handleExportJSON = useCallback(async () => {
    try {
      if (!thread) return;

      const mappedThreadData = await mapRowDataForExport(
        [thread],
        exportColumns,
      );
      const mappedTraces = await mapRowDataForExport(
        traces,
        traceExportColumns,
      );

      const dataWithConversationHistory = {
        ...mappedThreadData[0],
        conversation_history: mappedTraces,
      };

      const fileName = `${threadId}-thread.json`;
      const blob = new Blob(
        [JSON.stringify(dataWithConversationHistory, null, 2)],
        {
          type: "application/json;charset=utf-8",
        },
      );
      FileSaver.saveAs(blob, fileName);

      toast({
        title: "Export successful",
        description: "Exported thread to JSON",
      });
    } catch (error) {
      toast({
        title: "Export failed",
        description: get(error, "message", "Failed to export"),
        variant: "destructive",
      });
    }
  }, [thread, threadId, exportColumns, traces, traceExportColumns]);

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

  useHotkeys(
    "a",
    (e) => {
      e.preventDefault();
      setActiveSection(DetailsActionSection.Annotate);
    },
    { enableOnFormTags: false, enabled: canAnnotateTraceSpanThread },
    [setActiveSection, canAnnotateTraceSpanThread],
  );

  const bodyStyle = {
    ...(height && { height: `${height}px` }),
  };

  const renderHeader = () => {
    return (
      <div className="flex flex-col gap-2">
        <div className="comet-body-s flex w-full flex-wrap items-center gap-3 pl-1 text-foreground">
          <TooltipWrapper content="Thread start time">
            <div className="flex items-center gap-1">
              <Calendar className="size-3.5 shrink-0 text-muted-slate" />
              {thread?.start_time ? formatDate(thread?.start_time) : "NA"}
            </div>
          </TooltipWrapper>
          <TooltipWrapper
            content={
              hiddenTracesCount && thread?.number_of_messages
                ? `${thread.number_of_messages} messages in the thread, hidden ones included`
                : "Number of messages in the thread"
            }
          >
            <div className="flex items-center gap-1">
              <Hash className="size-3.5 shrink-0 text-muted-slate" />
              {thread?.number_of_messages
                ? `${Math.max(
                    thread.number_of_messages -
                      hiddenTracesCount * MESSAGES_PER_TRACE,
                    0,
                  )} messages`
                : "NA"}
            </div>
          </TooltipWrapper>
          <TooltipWrapper content="Thread duration">
            <div className="flex items-center gap-1">
              <Clock className="size-3.5 shrink-0 text-muted-slate" />
              {formatDuration(thread?.duration, false)}
            </div>
          </TooltipWrapper>
          {!isUndefined(thread?.total_estimated_cost) && (
            <CostBreakdownHoverCard
              target={{
                kind: "thread",
                projectId,
                threadId,
                cost: thread?.total_estimated_cost,
              }}
              tooltip={`Estimated cost ${formatCost(
                thread?.total_estimated_cost,
                { modifier: "full" },
              )}`}
            >
              <div className="flex items-center gap-1">
                <Coins className="size-3.5 shrink-0 text-muted-slate" />
                {formatCost(thread?.total_estimated_cost)}
              </div>
            </CostBreakdownHoverCard>
          )}
          {Boolean(threadFeedbackScores.length) && (
            <FeedbackScoreHoverCard scores={threadFeedbackScores}>
              <div className="flex items-center gap-1">
                <PenLine className="size-3.5 shrink-0 text-muted-slate" />
                {threadFeedbackScores.length} scores
              </div>
            </FeedbackScoreHoverCard>
          )}
        </div>
        {thread && (
          <ThreadDetailsTags
            tags={threadTags}
            threadId={thread.thread_model_id}
            projectId={projectId}
          />
        )}
      </div>
    );
  };

  const renderBody = () => {
    return (
      <Tabs
        defaultValue="messages"
        value={currentActiveTab}
        onValueChange={setActiveTab}
      >
        <div
          className="mx-4 flex items-center justify-between gap-2"
          data-panel-tabs="true"
        >
          <TabsList variant="segmented-primary">
            <TabsTrigger variant="segmented-primary" size="sm" value="messages">
              Messages
            </TabsTrigger>
            <TabsTrigger
              variant="segmented-primary"
              size="sm"
              value="feedback_scores"
            >
              Feedback scores
            </TabsTrigger>
          </TabsList>
          {currentActiveTab === "messages" && (
            <InternalTracesToggle traces={traces} keepTraceId={traceId} />
          )}
        </div>
        <TabsContent value="messages">
          {isTracesPending ? (
            <ThreadMessagesSkeleton />
          ) : (
            <MediaProvider media={media}>
              <div style={bodyStyle} ref={setMessagesNode}>
                {traces.length > 0 && !visibleTraces.length ? (
                  <NoData message={ONLY_INTERNAL_CALLS_MESSAGE} icon={null} />
                ) : searchTerm && !searchedTraces.length ? (
                  <NoData message={NO_SEARCH_MATCHES_MESSAGE} icon={null} />
                ) : (
                  <TraceMessages
                    traces={searchedTraces}
                    handleOpenTrace={handleOpenTrace}
                    traceId={traceId}
                    content={
                      media.length > 0 && (
                        <Accordion
                          type="multiple"
                          defaultValue={["attachments"]}
                          className="mb-2"
                        >
                          <AttachmentsList media={media} />
                        </Accordion>
                      )
                    }
                  />
                )}
              </div>
            </MediaProvider>
          )}
        </TabsContent>
        <TabsContent value="feedback_scores">
          <div style={bodyStyle} className="overflow-y-auto px-4">
            <ConfigurableFeedbackScoreTable
              onDeleteFeedbackScore={
                canAnnotateTraceSpanThread
                  ? handleDeleteFeedbackScore
                  : undefined
              }
              feedbackScores={threadFeedbackScores}
              onAddHumanReview={() =>
                setActiveSection(DetailsActionSection.Annotate)
              }
              entityType="thread"
            />
            {canAnnotateTraceSpanThread && (
              <ThreadFeedbackScoresInfo
                feedbackScores={threadFeedbackScores}
                onAddHumanReview={() =>
                  setActiveSection(DetailsActionSection.Annotate)
                }
              />
            )}
          </div>
        </TabsContent>
      </Tabs>
    );
  };

  const renderContent = () => {
    if (!isThreadPending && !thread) {
      return <NoData />;
    }

    return (
      <div className="relative size-full">
        <ResizablePanelGroup direction="horizontal" autoSaveId="trace-sidebar">
          <ResizablePanel id="thread-viewer" defaultSize={70} minSize={50}>
            <div className="flex size-full flex-col">
              <div className="flex h-10 shrink-0 items-center gap-2 border-b bg-muted/50 px-4">
                <div className="relative flex flex-1 items-center">
                  <span className="comet-body-xs-accented whitespace-nowrap text-foreground">
                    Inspect
                  </span>
                  <div className="flex-auto" />
                  <ExpandableSearchInput
                    value={search ?? undefined}
                    placeholder="Search messages"
                    onChange={handleSearchChange}
                    onPrev={findPrev}
                    onNext={findNext}
                    disabled={isTracesPending}
                    buttonVariant="ghost"
                    tooltip="Search messages"
                    overlayExpand
                  />
                </div>
                {!hideAnnotateActions && (
                  <AddToDropdown
                    getDataForExport={async () => rows}
                    selectedRows={rows}
                    dataType="threads"
                    buttonVariant="ghost"
                    buttonSize="2xs"
                    disabled={isThreadPending}
                  />
                )}
                {canAnnotateTraceSpanThread && !hideAnnotateActions && (
                  <DetailsActionSectionToggle
                    activeSection={null}
                    setActiveSection={setActiveSection}
                    layoutSize={ButtonLayoutSize.Large}
                    type={DetailsActionSection.Annotate}
                    variant="ghost"
                    buttonSize="2xs"
                    hotkey="A"
                  />
                )}
              </div>
              <div ref={ref} className="relative min-h-0 flex-auto">
                <div className="p-4" data-panel-header="true">
                  {isThreadPending ? <ThreadHeaderSkeleton /> : renderHeader()}
                </div>
                <div data-panel-body="true">
                  {isThreadPending ? <ThreadMessagesSkeleton /> : renderBody()}
                </div>
              </div>
            </div>
          </ResizablePanel>
          {Boolean(currentActiveSection) &&
            canAnnotateTraceSpanThread &&
            thread && (
              <>
                <ResizableHandle />
                <ResizablePanel
                  id="thread-last-section-viewer"
                  defaultSize={30}
                  minSize={30}
                >
                  {currentActiveSection === DetailsActionSection.Annotate && (
                    <ThreadAnnotatePanel
                      threadId={threadId}
                      threadModelId={thread.thread_model_id}
                      projectId={projectId}
                      projectName={projectName}
                      activeSection={activeSection}
                      setActiveSection={setActiveSection}
                      feedbackScores={threadFeedbackScores}
                      comments={threadComments}
                    />
                  )}
                </ResizablePanel>
              </>
            )}
        </ResizablePanelGroup>
      </div>
    );
  };

  const renderHeaderContent = () => {
    return (
      <ResizableSidePanelTopBar
        variant="info"
        title={
          <TooltipWrapper content={`Thread ID: ${threadId}`}>
            <span>Thread</span>
          </TooltipWrapper>
        }
        titleSuffix={
          <CopyEntityActions
            className="pl-1"
            entityId={threadId}
            entityLabel="thread"
          />
        }
        leftIcon={
          <div className="relative flex size-4 shrink-0 items-center justify-center rounded bg-[var(--thread-icon-background)] text-[var(--thread-icon-text)]">
            <MessagesSquare className="size-2" />
          </div>
        }
        onClose={onClose}
      >
        <DropdownMenu>
          <DropdownMenuTrigger asChild>
            <Button variant="outline" size="icon-2xs">
              <span className="sr-only">Actions menu</span>
              <MoreHorizontal />
            </Button>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="end" className="w-52">
            {(["csv", "json"] as const).map((format) => {
              const handler =
                format === "csv" ? handleExportCSV : handleExportJSON;
              const item = (
                <DropdownMenuItem
                  key={format}
                  onClick={handler}
                  disabled={!isExportEnabled}
                >
                  <Download className="mr-2 size-4" />
                  Export as {format.toUpperCase()}
                </DropdownMenuItem>
              );

              return isExportEnabled ? (
                item
              ) : (
                <TooltipWrapper
                  key={format}
                  content="Export functionality is disabled for this installation"
                  side="left"
                >
                  <div>{item}</div>
                </TooltipWrapper>
              );
            })}
            {canDeleteTraces && (
              <>
                <DropdownMenuSeparator />
                <DropdownMenuItem
                  onClick={() => setPopupOpen(true)}
                  variant="destructive"
                >
                  <Trash className="mr-2 size-4" />
                  Delete
                </DropdownMenuItem>
              </>
            )}
          </DropdownMenuContent>
        </DropdownMenu>
        {canDeleteTraces && (
          <ConfirmDialog
            open={popupOpen}
            setOpen={setPopupOpen}
            onConfirm={handleThreadDelete}
            title="Delete thread"
            description="Deleting a thread will also remove all traces linked to it and their data. This action can’t be undone. Are you sure you want to continue?"
            confirmText="Delete thread"
            confirmButtonVariant="destructive"
          />
        )}

        <ResizableSidePanelArrowNavigation
          horizontalNavigation={horizontalNavigation}
        />

        <TooltipWrapper content="View all traces for this thread">
          <Button
            variant="outline"
            size="2xs"
            onClick={() => {
              navigate({
                to: "/$workspaceName/projects/$projectId/logs",
                params: {
                  projectId,
                  workspaceName,
                },
                search: {
                  logsType: LOGS_TYPE.traces,
                  traces_filters: [
                    {
                      id: "thread_id_filter",
                      field: "thread_id",
                      type: COLUMN_TYPE.string,
                      operator: "=",
                      value: threadId,
                    },
                  ],
                },
              });
            }}
          >
            Traces
            <ArrowUpRight className="ml-1 size-3.5" />
          </Button>
        </TooltipWrapper>

        <AnnotationQueuesNavigation queues={thread?.annotation_queues} />
      </ResizableSidePanelTopBar>
    );
  };

  return (
    <ResizableSidePanel
      panelId="thread"
      entity="thread"
      open={open}
      header={renderHeaderContent()}
      onClose={onClose}
      initialWidth={0.5}
      minWidth={700}
      horizontalNavigation={horizontalNavigation}
      container={container}
    >
      {renderContent()}
    </ResizableSidePanel>
  );
};

export default ThreadDetailsPanel;
