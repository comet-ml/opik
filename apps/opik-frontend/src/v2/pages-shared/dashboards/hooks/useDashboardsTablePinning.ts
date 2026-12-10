import { useCallback, useEffect, useMemo } from "react";
import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import {
  OnChangeFn,
  RowPinningState,
  functionalUpdate,
} from "@tanstack/react-table";
import { DASHBOARDS_KEY, INSIGHTS_VIEWS_KEY } from "@/api/api";
import { Dashboard } from "@/types/dashboard";
import { PinningConfig } from "@/shared/DataTable/DataTable";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useDashboardPins from "@/v2/pages-shared/dashboards/hooks/useDashboardPins";

type UseDashboardsTablePinningParams = {
  projectId?: string;
  rows: Dashboard[];
  queryKey: typeof DASHBOARDS_KEY | typeof INSIGHTS_VIEWS_KEY;
  fetchByIds: (
    context: QueryFunctionContext,
    workspaceName: string,
    ids: string[],
  ) => Promise<Dashboard[]>;
};

const useDashboardsTablePinning = ({
  projectId,
  rows,
  queryKey,
  fetchByIds,
}: UseDashboardsTablePinningParams) => {
  const workspaceName = useActiveWorkspaceName();
  const { ids: pinnedIds, pin, unpin, forget } = useDashboardPins(projectId);

  const missingIds = useMemo(() => {
    const loadedIds = new Set(rows.map((row) => row.id));
    return pinnedIds.filter((id) => !loadedIds.has(id));
  }, [rows, pinnedIds]);

  const { data: missingDashboards, isSuccess } = useQuery({
    queryKey: [
      queryKey,
      "pinned-rows",
      { workspaceName, projectId, ids: missingIds },
    ],
    queryFn: (context) => fetchByIds(context, workspaceName, missingIds),
    enabled: missingIds.length > 0,
  });

  const deletedKey = useMemo(() => {
    if (!isSuccess) return "";
    const found = new Set(missingDashboards.map((dashboard) => dashboard.id));
    return missingIds.filter((id) => !found.has(id)).join(",");
  }, [isSuccess, missingDashboards, missingIds]);

  useEffect(() => {
    if (deletedKey) forget(deletedKey.split(","));
  }, [deletedKey, forget]);

  const dashboards = useMemo(() => {
    const loadedIds = new Set(rows.map((row) => row.id));
    const extra = (missingDashboards ?? []).filter(
      (dashboard) => !loadedIds.has(dashboard.id),
    );
    return extra.length ? [...extra, ...rows] : rows;
  }, [missingDashboards, rows]);
  const rowPinning = useMemo<RowPinningState>(() => {
    const loadedIds = new Set(dashboards.map((d) => d.id));
    return {
      top: pinnedIds.filter((id) => loadedIds.has(id)),
      bottom: [],
    };
  }, [pinnedIds, dashboards]);

  const setRowPinning = useCallback<OnChangeFn<RowPinningState>>(
    (updater) => {
      const nextTop = new Set(functionalUpdate(updater, rowPinning).top ?? []);
      const prevTop = new Set(rowPinning.top);
      dashboards.forEach(({ id }) => {
        if (nextTop.has(id) && !prevTop.has(id)) {
          pin(id, "table");
        } else if (!nextTop.has(id) && prevTop.has(id)) {
          unpin(id, "table");
        }
      });
    },
    [rowPinning, dashboards, pin, unpin],
  );

  const pinningConfig = useMemo<PinningConfig>(
    () => ({ rowPinning, setRowPinning }),
    [rowPinning, setRowPinning],
  );

  return { dashboards, pinningConfig };
};

export default useDashboardsTablePinning;
