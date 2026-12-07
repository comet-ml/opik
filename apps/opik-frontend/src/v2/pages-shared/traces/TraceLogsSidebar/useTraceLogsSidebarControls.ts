import { useCallback } from "react";
import {
  BooleanParam,
  JsonParam,
  NumberParam,
  StringParam,
  useQueryParam,
} from "use-query-params";

import { Filter } from "@/types/filters";
import { DateRangePreset } from "@/shared/DateRangeSelect";
import { TLS_QUERY_PREFIX } from "@/v2/pages-shared/traces/TraceLogsView/constants";

/**
 * Open/close + filter wiring for the trace-logs sidebar, backed by the shared `tls_*` query params.
 * Used by both the trigger button and a standalone page-level sidebar so a single sidebar instance
 * can be driven by many triggers (e.g. one per online-evaluation rule row) without each trigger
 * mounting its own sidebar.
 */
export const useTraceLogsSidebarControls = () => {
  const [open = false, setOpen] = useQueryParam(
    `${TLS_QUERY_PREFIX}open`,
    BooleanParam,
    { updateType: "replaceIn" },
  );
  const [, setTlsFilters] = useQueryParam(
    `${TLS_QUERY_PREFIX}filters`,
    JsonParam,
    { updateType: "replaceIn" },
  );
  const [, setTlsScope] = useQueryParam(`${TLS_QUERY_PREFIX}scope`, JsonParam, {
    updateType: "replaceIn",
  });
  const [, setTlsScopeLabel] = useQueryParam(
    `${TLS_QUERY_PREFIX}scopeLabel`,
    StringParam,
    { updateType: "replaceIn" },
  );
  const [, setTlsTrace] = useQueryParam(
    `${TLS_QUERY_PREFIX}trace`,
    StringParam,
    {
      updateType: "replaceIn",
    },
  );
  const [, setTlsSpan] = useQueryParam(`${TLS_QUERY_PREFIX}span`, StringParam, {
    updateType: "replaceIn",
  });
  const [, setTlsTimeRange] = useQueryParam(
    `${TLS_QUERY_PREFIX}time_range`,
    StringParam,
    { updateType: "replaceIn" },
  );
  const [, setTlsSearch] = useQueryParam(
    `${TLS_QUERY_PREFIX}search`,
    StringParam,
    { updateType: "replaceIn" },
  );
  const [, setTlsPage] = useQueryParam(`${TLS_QUERY_PREFIX}page`, NumberParam, {
    updateType: "replaceIn",
  });
  const [, setTlsThread] = useQueryParam(
    `${TLS_QUERY_PREFIX}thread`,
    StringParam,
    {
      updateType: "replaceIn",
    },
  );

  const openSidebar = useCallback(
    (
      sourceFilters?: Filter[],
      scope?: { locked?: boolean; label?: string },
      // Opens the view on this range instead of the one it last kept, for triggers whose label
      // counts traces in a fixed window. The user can still change it inside the view.
      dateRange?: DateRangePreset,
    ) => {
      // A locked scope (e.g. the per-evaluator Evaluation traces sidebar) constrains the query but
      // is not user-editable; a plain source filter is seeded into the editable filter bar. Always
      // (re)write both params on open so an unfiltered/relabeled trigger can't reuse stale state.
      if (scope?.locked) {
        setTlsScope(sourceFilters?.length ? sourceFilters : undefined);
        setTlsScopeLabel(scope.label);
        setTlsFilters(undefined);
      } else {
        setTlsFilters(sourceFilters?.length ? sourceFilters : undefined);
        setTlsScope(undefined);
        setTlsScopeLabel(undefined);
      }
      if (dateRange) {
        setTlsTimeRange(dateRange);
      }
      // A search or page kept from the last open would hide part of the new trigger's traces.
      setTlsSearch(undefined);
      setTlsPage(undefined);
      setOpen(true);
    },
    [
      setTlsFilters,
      setTlsScope,
      setTlsScopeLabel,
      setTlsTimeRange,
      setTlsSearch,
      setTlsPage,
      setOpen,
    ],
  );

  const closeSidebar = useCallback(() => {
    setOpen(undefined);
    setTlsFilters(undefined);
    setTlsScope(undefined);
    setTlsScopeLabel(undefined);
    setTlsTrace(undefined);
    setTlsSpan(undefined);
    setTlsThread(undefined);
  }, [
    setOpen,
    setTlsFilters,
    setTlsScope,
    setTlsScopeLabel,
    setTlsTrace,
    setTlsSpan,
    setTlsThread,
  ]);

  return { open: Boolean(open), openSidebar, closeSidebar };
};
