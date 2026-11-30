import React, { useCallback, useEffect, useMemo, useRef } from "react";

import {
  addAllParentIds,
  constructDataMapAndSearchIds,
  filterFunction,
} from "./helpers";
import { Span, Trace } from "@/types/traces";
import { Filters } from "@/types/filters";
import { SPANS_COLORS_MAP, TRACE_TYPE_FOR_TREE } from "@/constants/traces";
import NoData from "@/shared/NoData/NoData";
import VirtualizedTreeViewer from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceTreeViewer/VirtualizedTreeViewer";
import useTreeDetailsStore, {
  TreeNode,
  TreeNodeConfig,
} from "@/v2/pages-shared/traces/TraceDetailsPanel/TreeDetailsStore";

export const MISSING_TRACE_NAME = "Missing trace";

type TraceTreeViewerProps = {
  traceId: string;
  // Absent when the trace was never received: a placeholder holding only the
  // trace id then stands in as the root of its spans.
  trace?: Trace;
  spans?: Span[];
  rowId: string;
  onSelectRow: (id: string) => void;
  search?: string;
  filters: Filters;
  config: TreeNodeConfig;
};

const TraceTreeViewer: React.FunctionComponent<TraceTreeViewerProps> = ({
  traceId,
  trace,
  spans,
  rowId,
  onSelectRow,
  search,
  filters,
  config,
}) => {
  const traceSpans = useMemo(() => spans ?? [], [spans]);
  const scrollRef = useRef<HTMLDivElement>(null);

  const hasSearch = Boolean(search && search.length);
  const hasFilter = Boolean(filters.length);
  const hasSearchOrFilter = hasSearch || hasFilter;

  const predicate = useCallback(
    (data: Span | Trace) =>
      !hasSearch && !hasFilter ? true : filterFunction(data, filters, search),
    [hasSearch, hasFilter, search, filters],
  );

  const { filteredTraceSpans, searchIds } = useMemo(() => {
    const retVal: {
      searchIds: Set<string>;
      filteredTraceSpans: Span[] | null;
    } = {
      searchIds: new Set(),
      filteredTraceSpans: traceSpans,
    };

    if (!hasSearchOrFilter) return retVal;

    const [dataMap, searchIds] = constructDataMapAndSearchIds(
      trace,
      traceSpans,
      predicate,
    );
    const parentIds = addAllParentIds(searchIds, dataMap);

    retVal.searchIds = searchIds;
    retVal.filteredTraceSpans =
      searchIds.size === 0
        ? null
        : traceSpans.filter(
            (traceSpan) =>
              searchIds.has(traceSpan.id) || parentIds.has(traceSpan.id),
          );

    return retVal;
  }, [traceSpans, hasSearchOrFilter, trace, predicate]);

  const { tree, setTree } = useTreeDetailsStore();

  useEffect(() => {
    if (!filteredTraceSpans) {
      setTree([]);
      return;
    }

    const spans = filteredTraceSpans
      .filter((span) => span.trace_id === traceId)
      .sort((s1, s2) => s1.start_time.localeCompare(s2.start_time));

    // Without a trace, the timeline spans its spans' own range.
    const spansStartTime = Math.min(
      ...spans.map((span) => new Date(span.start_time).getTime()),
    );
    const spansEndTime = Math.max(
      ...spans.map((span) =>
        new Date(span.end_time || span.start_time).getTime(),
      ),
    );
    const sharedData = trace
      ? {
          maxStartTime: new Date(trace.start_time).getTime(),
          maxEndTime: new Date(trace.end_time).getTime(),
          maxDuration: trace.duration,
        }
      : {
          maxStartTime: spansStartTime,
          maxEndTime: spansEndTime,
          maxDuration: spansEndTime - spansStartTime,
        };

    const lookup: Record<string, TreeNode> = {};
    const retVal: TreeNode[] = [];

    if (trace) {
      lookup[trace.id] = {
        id: trace.id,
        name: trace.name,
        data: {
          ...trace,
          ...sharedData,
          spanColor: SPANS_COLORS_MAP[TRACE_TYPE_FOR_TREE],
          parent_span_id: "",
          trace_id: trace.id,
          type: TRACE_TYPE_FOR_TREE,
          tokens: trace.usage?.total_tokens,
          duration: trace.duration,
          startTimestamp: new Date(trace.start_time).getTime(),
          name: trace.name,
          hasError: Boolean(trace.error_info),
          isInSearch:
            searchIds.size === 0 ? undefined : searchIds.has(trace.id),
        },
        children: [],
      };
    } else {
      lookup[traceId] = {
        id: traceId,
        name: MISSING_TRACE_NAME,
        data: {
          ...sharedData,
          id: traceId,
          trace_id: traceId,
          parent_span_id: "",
          name: MISSING_TRACE_NAME,
          type: TRACE_TYPE_FOR_TREE,
          // No duration of its own, so no timeline bar
          maxDuration: 0,
          isInSearch: searchIds.size === 0 ? undefined : false,
        } as TreeNode["data"],
        children: [],
      };
    }
    retVal.push(lookup[traceId]);

    spans.forEach((span) => {
      lookup[span.id] = {
        id: span.id,
        name: span.name,
        data: {
          ...span,
          ...sharedData,
          spanColor: SPANS_COLORS_MAP[span.type],
          tokens: span.usage?.total_tokens,
          duration: span.duration,
          startTimestamp: new Date(span.start_time).getTime(),
          hasError: Boolean(span.error_info),
          isInSearch: searchIds.size === 0 ? undefined : searchIds.has(span.id),
        },
        children: [],
      };
    });

    spans.forEach((span: Span) => {
      const parent = lookup[span.parent_span_id] ?? lookup[traceId];
      parent.children?.push(lookup[span.id]);
    });

    setTree(retVal);
  }, [filteredTraceSpans, trace, traceId, searchIds, setTree]);

  return (
    <div
      className="relative size-full overflow-y-auto overflow-x-hidden pb-4"
      ref={scrollRef}
    >
      <div className="max-w-full pt-3">
        {tree.length ? (
          <VirtualizedTreeViewer
            scrollRef={scrollRef}
            config={config}
            rowId={rowId}
            onRowIdChange={onSelectRow}
          />
        ) : (
          <NoData message="No results" icon={null} />
        )}
      </div>
    </div>
  );
};

export default TraceTreeViewer;
