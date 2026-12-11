import { useCallback } from "react";
import useDashboardBatchDeleteMutation from "@/api/dashboards/useDashboardBatchDeleteMutation";
import useInsightsViewBatchDeleteMutation from "@/api/insights-views/useInsightsViewBatchDeleteMutation";
import useDashboardPins from "@/v2/pages-shared/dashboards/hooks/useDashboardPins";

const useDeleteDashboards = (projectId?: string) => {
  const { mutate: deleteWorkspaceDashboards } =
    useDashboardBatchDeleteMutation();
  const { mutate: deleteProjectDashboards } =
    useInsightsViewBatchDeleteMutation();
  const { forget } = useDashboardPins(projectId);

  return useCallback(
    (ids: string[]) => {
      const deleteDashboards = projectId
        ? deleteProjectDashboards
        : deleteWorkspaceDashboards;
      deleteDashboards({ ids }, { onSuccess: () => forget(ids) });
    },
    [projectId, deleteProjectDashboards, deleteWorkspaceDashboards, forget],
  );
};

export default useDeleteDashboards;
