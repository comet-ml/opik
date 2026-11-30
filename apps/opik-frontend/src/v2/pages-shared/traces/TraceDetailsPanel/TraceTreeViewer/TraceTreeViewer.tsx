import React, { useCallback, useEffect, useMemo, useRef } from "react";

import {
  addAllParentIds,
  buildTraceTree,
  constructDataMapAndSearchIds,
  filterFunction,
} from "./helpers";
import { Span, Trace } from "@/types/traces";
import { Filters } from "@/types/filters";
import NoData from "@/shared/NoData/NoData";
import VirtualizedTreeViewer from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceTreeViewer/VirtualizedTreeViewer";
import useTreeDetailsStore, {
  TreeNodeConfig,
} from "@/v2/pages-shared/traces/TraceDetailsPanel/TreeDetailsStore";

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

    setTree(buildTraceTree(trace, traceId, filteredTraceSpans, searchIds));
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
