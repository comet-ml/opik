import { useEffect, useMemo } from "react";
import { useParams } from "@tanstack/react-router";
import { useQueryClient } from "@tanstack/react-query";
import usePinnedEntities from "@/hooks/usePinnedEntities";
import useInsightsViewsPinned from "@/api/insights-views/useInsightsViewsPinned";
import { INSIGHTS_VIEWS_KEY } from "@/api/api";
import { DASHBOARDS_PIN_ENTITY_TYPE } from "@/lib/dashboard/utils";
import { useActiveProjectId } from "@/store/AppStore";

const useProjectPinnedDashboards = (ids: string[]) => {
  const activeProjectId = useActiveProjectId() ?? undefined;
  const urlProjectId = useParams({
    strict: false,
    select: (params) => params.projectId,
  });
  const isResolved = !urlProjectId || urlProjectId === activeProjectId;
  const projectId = isResolved ? activeProjectId : undefined;
  const { hasStoredPins, pin } = usePinnedEntities(
    DASHBOARDS_PIN_ENTITY_TYPE,
    projectId,
  );
  const { data, isPlaceholderData } = useInsightsViewsPinned({
    projectId,
    ids,
  });

  const queryClient = useQueryClient();

  useEffect(() => {
    if (!data || isPlaceholderData || hasStoredPins) return;
    [...data.defaults].reverse().forEach((dashboard) => pin(dashboard.id));
    if (data.defaults.length > 0) {
      queryClient.invalidateQueries({
        queryKey: [INSIGHTS_VIEWS_KEY],
        predicate: (query) => query.queryKey[1] !== "pinned",
      });
    }
  }, [data, isPlaceholderData, hasStoredPins, pin, queryClient]);

  return useMemo(() => {
    const views = [...(data?.pinned ?? []), ...(data?.defaults ?? [])];
    return ids.flatMap((id) => {
      const view = views.find((candidate) => candidate.id === id);
      return view ? [{ id, name: view.name }] : [];
    });
  }, [ids, data]);
};

export default useProjectPinnedDashboards;
