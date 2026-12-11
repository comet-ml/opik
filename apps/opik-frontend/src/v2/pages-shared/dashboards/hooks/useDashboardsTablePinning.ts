import { useCallback, useEffect, useMemo } from "react";
import {
  OnChangeFn,
  RowPinningState,
  functionalUpdate,
} from "@tanstack/react-table";
import useDashboardsList from "@/api/dashboards/useDashboardsList";
import useInsightsViewsList from "@/api/insights-views/useInsightsViewsList";
import { MAX_DASHBOARD_PINS } from "@/lib/dashboard/utils";
import { Dashboard } from "@/types/dashboard";
import { PinningConfig } from "@/shared/DataTable/DataTable";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useDashboardPins from "@/v2/pages-shared/dashboards/hooks/useDashboardPins";

type UseDashboardsTablePinningParams = {
  projectId?: string;
  rows: Dashboard[];
};

const useDashboardsTablePinning = ({
  projectId,
  rows,
}: UseDashboardsTablePinningParams) => {
  const workspaceName = useActiveWorkspaceName();
  const { ids: pinnedIds, pin, unpin, forget } = useDashboardPins(projectId);

  const missingIds = useMemo(() => {
    const loadedIds = new Set(rows.map((row) => row.id));
    return pinnedIds
      .filter((id) => !loadedIds.has(id))
      .slice(0, MAX_DASHBOARD_PINS);
  }, [rows, pinnedIds]);

  const listParams = {
    workspaceName,
    ids: missingIds,
    page: 1,
    size: missingIds.length,
  };
  const enabled = missingIds.length > 0;
  const workspaceList = useDashboardsList(listParams, {
    enabled: enabled && !projectId,
  });
  const projectList = useInsightsViewsList(
    { ...listParams, projectId },
    { enabled: enabled && Boolean(projectId) },
  );
  const { data, isSuccess } = projectId ? projectList : workspaceList;
  const missingDashboards = data?.content;

  const deletedKey = useMemo(() => {
    if (!isSuccess) return "";
    const found = new Set(
      (missingDashboards ?? []).map((dashboard) => dashboard.id),
    );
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
