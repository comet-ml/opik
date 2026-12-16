import React, { useEffect } from "react";
import { useRouterState } from "@tanstack/react-router";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { useActiveProjectId } from "@/store/AppStore";
import useProjectTopics from "@/api/topics/useProjectTopics";
import useTopicsSeen from "@/hooks/useTopicsSeen";
import { Tag } from "@/ui/tag";
import { hasTopicsMap } from "@/v2/pages/TopicsPage/helpers/pageState";

// Projects whose badge was reported in this page load: it stays mounted and re-renders on every refetch.
const reportedProjects = new Set<string>();

type TopicsNavBadgeProps = {
  collapsed: boolean;
};

// "Ready" on the Topics item once the page shows the project's map, until the user opens it. A dot on the collapsed
// rail. Once the map is seen the badge reads nothing.
const TopicsNavBadge: React.FC<TopicsNavBadgeProps> = ({ collapsed }) => {
  const projectId = useActiveProjectId() ?? "";
  const seen = useTopicsSeen(projectId);
  // As the Diagnostics badge: re-check when the user comes back to the tab, no timer. Only this observer does it. Not
  // "always": the read is costly and shares the page's rate limit, so a return inside the 5-minute stale time reuses it.
  const { data } = useProjectTopics(
    { projectId },
    { enabled: !seen, refetchOnWindowFocus: true },
  );

  const isOnTopics = useRouterState({
    select: (state) => state.location.pathname.endsWith("/topics"),
  });

  const shown = !seen && hasTopicsMap(data);
  useEffect(() => {
    // On the page itself the badge invites no one: a map that gets ready there clears it at once.
    if (!shown || isOnTopics || reportedProjects.has(projectId)) return;
    reportedProjects.add(projectId);
    trackEvent(OpikEvent.TOPICS_NAV_BADGE_SHOWN, {
      project_id: projectId,
      collapsed,
    });
  }, [shown, isOnTopics, projectId, collapsed]);

  if (!shown) return null;

  return collapsed ? (
    <span className="absolute right-0.5 top-0.5 flex items-center justify-center">
      <span className="size-1.5 rounded-full bg-primary" />
      <span className="sr-only">Ready</span>
    </span>
  ) : (
    <span className="ml-auto flex shrink-0 items-center justify-center pl-1">
      <Tag size="sm" className="h-5 px-1.5 leading-[18px] text-foreground">
        Ready
      </Tag>
    </span>
  );
};

export default TopicsNavBadge;
