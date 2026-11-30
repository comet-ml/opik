import React, { useCallback, useEffect, useMemo, useState } from "react";
import sortBy from "lodash/sortBy";
import groupBy from "lodash/groupBy";
import isFunction from "lodash/isFunction";
import { Braces, Database, ListTree, MessagesSquare } from "lucide-react";
import { Link, useLocation } from "@tanstack/react-router";
import {
  ResizableHandle,
  ResizablePanel,
  ResizablePanelGroup,
} from "@/ui/resizable";

import SyntaxHighlighter from "@/shared/SyntaxHighlighter/SyntaxHighlighter";
import AttachmentsList from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceDataViewer/AttachmentsList";
import { MediaProvider } from "@/shared/PrettyLLMMessage/llmMessages";
import { useExperimentItemMedia } from "@/hooks/useExperimentItemMedia";
import NoData from "@/shared/NoData/NoData";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import CopyButton from "@/shared/CopyButton/CopyButton";
import ExperimentMessagesViewer from "@/v2/pages-shared/experiments/ExperimentMessagesViewer/ExperimentMessagesViewer";
import {
  getHiddenOutputKeys,
  outputRendersAsMessages,
} from "@/v2/pages-shared/experiments/ExperimentMessagesViewer/outputRendersAsMessages";
import { Button } from "@/ui/button";
import { Tag } from "@/ui/tag";
import {
  DatasetItem,
  Experiment,
  ExperimentItem,
  ExperimentRunSummary,
} from "@/types/datasets";
import { RunStatus } from "@/types/test-suites";
import { OnChangeFn } from "@/types/shared";
import { traceExist, traceVisible } from "@/lib/traces";
import useAppStore, { useActiveProjectId } from "@/store/AppStore";
import { useObserveResizeNode } from "@/hooks/useObserveResizeNode";
import PassFailBadge from "./PassFailBadge";
import AssertionResultsTable from "./AssertionResultsTable";
import MultiRunTabs from "./MultiRunTabs";

type ExperimentRunOutputProps = {
  item: ExperimentItem;
  projectId?: string;
  preserveKey: string;
};

// 40px = SyntaxHighlighterLayout header (h-10)
const SYNTAX_HIGHLIGHTER_HEADER_HEIGHT = 40;

const ExperimentRunOutput: React.FC<ExperimentRunOutputProps> = ({
  item,
  projectId,
  preserveKey,
}) => {
  // Measured on the highlighter's own box rather than the whole output area,
  // so the raw toggle row and the attachments list above it are accounted for
  // and the last lines of a long output stay reachable.
  const [maxHeight, setMaxHeight] = useState("700px");
  const handleHighlighterResize = useCallback((node: HTMLDivElement) => {
    const available = node.clientHeight - SYNTAX_HIGHLIGHTER_HEADER_HEIGHT;
    setMaxHeight(`${Math.max(available, 100)}px`);
  }, []);
  const { ref: highlighterRef } = useObserveResizeNode<HTMLDivElement>(
    handleHighlighterResize,
  );

  const { media, transformedOutput } = useExperimentItemMedia({
    output: item.output,
    traceId: item.trace_id,
    projectId,
  });

  // The SDK stores a test-suite run as `{ input, output }`, the task's input
  // and its result, so the conversation is read from inside that wrapper.
  // Unwrapping after media extraction keeps one placeholder numbering across
  // both sides.
  const messages = useMemo(() => {
    const wrapper = transformedOutput as Record<string, unknown> | undefined;
    if (!wrapper || !outputRendersAsMessages(wrapper.output)) return null;
    return {
      input: wrapper.input,
      output: wrapper.output,
      hiddenOutputKeys: getHiddenOutputKeys(wrapper.output),
    };
  }, [transformedOutput]);

  // In the messages view, copy what it shows: the task's result, without the
  // task input the SDK wraps around it. The raw view still copies everything.
  const copyText = useMemo(() => {
    const output = item.output as Record<string, unknown> | undefined;
    return JSON.stringify(messages ? output?.output : output, null, 2);
  }, [item.output, messages]);

  // Scoped to the item because this component is reused across rows and runs:
  // a plain boolean would open every following item in raw mode too.
  const [rawOutputItemId, setRawOutputItemId] = useState<string | null>(null);
  const showRawOutput = rawOutputItemId === item.id;

  const rawToggleLabel = showRawOutput ? "Show as messages" : "Show raw output";
  const rawToggle = (
    <TooltipWrapper content={rawToggleLabel}>
      <Button
        variant="outline"
        size="icon-2xs"
        aria-label={rawToggleLabel}
        onClick={() => setRawOutputItemId(showRawOutput ? null : item.id)}
      >
        {showRawOutput ? <MessagesSquare /> : <Braces />}
      </Button>
    </TooltipWrapper>
  );

  const content =
    messages && !showRawOutput ? (
      <div className="h-full overflow-y-auto">
        <ExperimentMessagesViewer
          key={item.id}
          input={messages.input}
          output={messages.output}
          hiddenOutputKeys={messages.hiddenOutputKeys}
          actions={
            <>
              {rawToggle}
              <CopyButton
                text={copyText}
                message="Successfully copied output"
                tooltipText="Copy output"
                variant="outline"
                size="icon-2xs"
              />
            </>
          }
        />
      </div>
    ) : (
      <div className="flex h-full flex-col">
        {messages && <div className="flex justify-end pb-1">{rawToggle}</div>}
        <div ref={highlighterRef} className="min-h-0 flex-1">
          <SyntaxHighlighter
            data={transformedOutput as object}
            preserveKey={preserveKey}
            maxHeight={maxHeight}
          />
        </div>
      </div>
    );

  if (!media.length) {
    return content;
  }

  return (
    <MediaProvider media={media}>
      <div className="flex h-full flex-col gap-2">
        <AttachmentsList media={media} />
        <div className="min-h-0 flex-1">{content}</div>
      </div>
    </MediaProvider>
  );
};

type SingleExperimentSectionProps = {
  experimentItems: ExperimentItem[];
  experimentName: string;
  status: RunStatus | undefined;
  openTrace: OnChangeFn<string>;
  sectionIdx: number;
  projectId?: string;
};

const SingleExperimentSection: React.FC<SingleExperimentSectionProps> = ({
  experimentItems,
  experimentName,
  status,
  openTrace,
  sectionIdx,
  projectId,
}) => {
  const [activeRunIndex, setActiveRunIndex] = useState(0);

  const sortedItems = useMemo(
    () => sortBy(experimentItems, "created_at"),
    [experimentItems],
  );

  useEffect(() => setActiveRunIndex(0), [experimentItems]);

  const resolvedStatus =
    status ?? (sortedItems.length > 0 ? sortedItems[0].status : undefined);

  const activeItem = sortedItems[activeRunIndex];
  const showGoToTraces =
    activeItem && traceExist(activeItem) && traceVisible(activeItem);

  const renderRunContent = (item: ExperimentItem, idx: number) => {
    const assertions = item.assertion_results ?? [];

    if (!traceExist(item)) {
      return (
        <div className="mt-16 flex-1">
          <NoData
            title="No related trace found"
            message="It looks like it was deleted or not created"
            className="min-h-24 text-center"
          />
        </div>
      );
    }

    return (
      <>
        <div className="min-h-0 flex-1 overflow-hidden">
          {item.output && (
            <ExperimentRunOutput
              item={item}
              projectId={projectId}
              preserveKey={`eval-suite-sidebar-output-${sectionIdx}-${idx}`}
            />
          )}
        </div>
        {assertions.length > 0 && (
          <div className="min-h-0 flex-1 overflow-hidden border-t border-border py-4">
            <AssertionResultsTable assertions={assertions} />
          </div>
        )}
      </>
    );
  };

  return (
    <div className="flex h-full flex-col px-6 pt-4">
      <div className="flex shrink-0 items-center justify-between pb-4">
        <div className="flex items-center gap-2">
          <h4 className="comet-body-accented truncate">{experimentName}</h4>
          <PassFailBadge status={resolvedStatus} />
        </div>
        {showGoToTraces && (
          <Tag
            variant="default"
            size="md"
            className="flex shrink-0 cursor-pointer items-center gap-1.5"
            onClick={(e) => {
              e.stopPropagation();
              if (isFunction(openTrace) && activeItem.trace_id) {
                openTrace(activeItem.trace_id);
              }
            }}
          >
            <ListTree className="size-3" />
            Trace
          </Tag>
        )}
      </div>
      <MultiRunTabs
        experimentItems={sortedItems}
        renderRunContent={renderRunContent}
        activeIndex={activeRunIndex}
        onActiveIndexChange={setActiveRunIndex}
      />
    </div>
  );
};

type ExperimentItemContentProps = {
  data?: DatasetItem["data"];
  experimentItems: ExperimentItem[];
  openTrace: OnChangeFn<string>;
  description?: string;
  experiments?: Experiment[];
  datasetId?: string;
  datasetItemId?: string;
  experimentsIds: string[];
  runSummariesByExperiment?: Record<string, ExperimentRunSummary>;
};

export const ExperimentItemContent: React.FC<ExperimentItemContentProps> = ({
  data,
  experimentItems,
  openTrace,
  description,
  experiments,
  datasetId,
  datasetItemId,
  experimentsIds,
  runSummariesByExperiment,
}) => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const activeProjectId = useActiveProjectId();
  const { href: currentHref } = useLocation();

  const itemsByExperiment = useMemo(
    () => groupBy(experimentItems, "experiment_id"),
    [experimentItems],
  );

  const experimentNameMap = useMemo(
    () =>
      Object.fromEntries((experiments ?? []).map((exp) => [exp.id, exp.name])),
    [experiments],
  );

  const experimentProjectIdMap = useMemo(
    () =>
      Object.fromEntries(
        (experiments ?? []).map((exp) => [exp.id, exp.project_id]),
      ),
    [experiments],
  );

  const renderItemContextPanel = () => (
    <ResizablePanel defaultSize={35} className="min-w-72">
      <div className="h-full overflow-auto pr-6 pt-4">
        <div className="flex items-center justify-between pb-4">
          <h4 className="comet-body-accented">Item context</h4>
          {datasetId && (
            <Link
              to="/$workspaceName/projects/$projectId/test-suites/$suiteId/items"
              params={{
                workspaceName,
                projectId: activeProjectId!,
                suiteId: datasetId,
              }}
              search={{
                ...(datasetItemId ? { row: datasetItemId } : {}),
                from: currentHref,
              }}
              onClick={(e) => e.stopPropagation()}
            >
              <Tag
                variant="default"
                size="md"
                className="flex cursor-pointer items-center gap-1.5"
              >
                <Database className="size-3" />
                View evaluation item
              </Tag>
            </Link>
          )}
        </div>
        {description && (
          <div className="pb-4">
            <h4 className="comet-body-s-accented px-0.5 pb-0.5">Description</h4>
            <div className="rounded-md border border-border px-3 py-2">
              <p className="comet-body-s truncate">{description}</p>
            </div>
          </div>
        )}
        <div>
          <h4 className="comet-body-s-accented px-0.5 pb-0.5">Data</h4>
          {data ? (
            <SyntaxHighlighter
              data={data}
              preserveKey="eval-suite-sidebar-context"
            />
          ) : (
            <NoData title="No data" className="min-h-24" />
          )}
        </div>
      </div>
    </ResizablePanel>
  );

  const autoSaveId =
    experimentsIds.length > 1
      ? "eval-suite-sidebar-compare"
      : "eval-suite-sidebar";

  return (
    <ResizablePanelGroup
      direction="horizontal"
      autoSaveId={autoSaveId}
      className="h-full"
    >
      {renderItemContextPanel()}
      {experimentsIds.map((expId, idx) => {
        const items = itemsByExperiment[expId] ?? [];
        const defaultName =
          experimentsIds.length > 1
            ? `Experiment ${idx + 1}`
            : "Experiment results";
        const name = experimentNameMap[expId] ?? defaultName;
        const status = runSummariesByExperiment?.[expId]?.status;

        return (
          <React.Fragment key={expId}>
            <ResizableHandle />
            <ResizablePanel className="min-w-72">
              <SingleExperimentSection
                experimentItems={items}
                experimentName={name}
                status={status}
                openTrace={openTrace}
                sectionIdx={idx}
                projectId={
                  experimentProjectIdMap[expId] ?? activeProjectId ?? undefined
                }
              />
            </ResizablePanel>
          </React.Fragment>
        );
      })}
    </ResizablePanelGroup>
  );
};

export default ExperimentItemContent;
