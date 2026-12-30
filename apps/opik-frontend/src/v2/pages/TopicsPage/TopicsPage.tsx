import React, { useEffect, useRef } from "react";
import { Navigate, useParams } from "@tanstack/react-router";
import useTopicsSeen from "@/hooks/useTopicsSeen";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { ProjectTopics } from "@/types/topics";
import { useActiveWorkspaceName } from "@/store/AppStore";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import PageBodyScrollContainer from "@/v2/layout/PageBodyScrollContainer/PageBodyScrollContainer";
import TopicsFirstRun from "@/v2/pages/TopicsPage/FirstRun/TopicsFirstRun";
import TopicsPageSkeleton from "@/v2/pages/TopicsPage/TopicsPageSkeleton";
import { TopicsLogsSidebar } from "@/v2/pages/TopicsPage/TopicsLogsLink";
import TopicsReady from "@/v2/pages/TopicsPage/TopicsReady";
import TopicsEmptyState from "@/v2/pages/TopicsPage/states/TopicsEmptyState";
import TopicsEmptyWindow from "@/v2/pages/TopicsPage/states/TopicsEmptyWindow";
import TopicsLoadError from "@/v2/pages/TopicsPage/states/TopicsLoadError";
import TopicsNotFound from "@/v2/pages/TopicsPage/states/TopicsNotFound";
import TopicsTooLarge from "@/v2/pages/TopicsPage/states/TopicsTooLarge";
import { TOPICS_HINT } from "@/v2/pages/TopicsPage/constants";
import { getFirstBuild } from "@/v2/pages/TopicsPage/helpers/firstBuild";
import {
  getTopicsPageState,
  TOPICS_PAGE_STATE,
  TopicsDataState,
  TopicsNoDataState,
} from "@/v2/pages/TopicsPage/helpers/pageState";
import useIsWideLayout from "@/v2/pages/TopicsPage/useIsWideLayout";
import useFirstBuildStart from "@/v2/pages/TopicsPage/useFirstBuildStart";
import useTopicsRead from "@/v2/pages/TopicsPage/useTopicsRead";

const NO_DATA_BODIES: Record<
  TopicsNoDataState,
  (isWide: boolean) => React.ReactNode
> = {
  [TOPICS_PAGE_STATE.loading]: (isWide) => (
    <TopicsPageSkeleton isWide={isWide} />
  ),
  [TOPICS_PAGE_STATE.notFound]: () => <TopicsNotFound />,
  [TOPICS_PAGE_STATE.loadError]: () => <TopicsLoadError />,
};

type DataBodyContext = {
  isWide: boolean;
  projectId: string;
  buildStartedAt?: number;
};

const DATA_BODIES: Record<
  TopicsDataState,
  (data: ProjectTopics, context: DataBodyContext) => React.ReactNode
> = {
  [TOPICS_PAGE_STATE.tooLarge]: () => <TopicsTooLarge />,
  [TOPICS_PAGE_STATE.collecting]: (data) => (
    <TopicsEmptyState
      traces={data.vectors_in_window ?? 0}
      minTraces={data.min_vectors ?? 0}
    />
  ),
  [TOPICS_PAGE_STATE.firstRun]: (data, { buildStartedAt }) => (
    <TopicsFirstRun data={data} buildStartedAt={buildStartedAt} />
  ),
  [TOPICS_PAGE_STATE.emptyWindow]: () => <TopicsEmptyWindow />,
  [TOPICS_PAGE_STATE.ready]: (data, { isWide, projectId }) => (
    <TopicsReady data={data} isWide={isWide} projectId={projectId} />
  ),
};

const TopicsPage: React.FC = () => {
  // From the URL, not the store: the store still holds the previous project until ProjectPage's effect runs.
  const { projectId } = useParams({ strict: false }) as { projectId: string };
  const workspaceName = useActiveWorkspaceName();
  const { ref: contentRef, isWide } = useIsWideLayout();
  const { data, isPending, isRetrying, httpStatus, isOff } = useTopicsRead(
    projectId,
    workspaceName,
  );
  const buildStartedAt = useFirstBuildStart(projectId, data);
  // Read in render, before TopicsReady's effect marks the map seen.
  const seen = useTopicsSeen(projectId);
  const page = getTopicsPageState(
    data,
    httpStatus,
    isPending || isWide === undefined,
  );

  // When the project, the state or the first build's step changes, not on each refetch.
  const reportedRef = useRef<string | undefined>(undefined);
  useEffect(() => {
    if (isOff || page.state === TOPICS_PAGE_STATE.loading) return;
    const pageData = "data" in page ? page.data : undefined;
    const firstBuild = getFirstBuild(pageData);
    const key = `${projectId}:${page.state}:${firstBuild}`;
    if (reportedRef.current === key) return;
    reportedRef.current = key;
    trackEvent(OpikEvent.TOPICS_PAGE_VIEWED, {
      project_id: projectId,
      state: page.state,
      first_build: firstBuild ?? undefined,
      is_first_map_view: page.state === TOPICS_PAGE_STATE.ready && !seen,
      topics_count: pageData?.topics.filter((topic) => topic.count > 0).length,
      new_topics_count: pageData?.topics.filter(
        (topic) => topic.count > 0 && topic.is_new,
      ).length,
    });
  }, [isOff, projectId, page, seen]);

  if (isOff) {
    return (
      <Navigate
        to="/$workspaceName/projects/$projectId/home"
        params={{ workspaceName, projectId }}
        replace
      />
    );
  }

  const renderBody = () => {
    return "data" in page
      ? DATA_BODIES[page.state](page.data, {
          isWide: Boolean(isWide),
          projectId,
          buildStartedAt,
        })
      : NO_DATA_BODIES[page.state](Boolean(isWide));
  };

  return (
    <PageBodyScrollContainer className="flex flex-col">
      <div className="flex shrink-0 flex-col gap-1 px-4 pb-4 pt-3">
        <TooltipWrapper content={TOPICS_HINT}>
          <h1
            tabIndex={0}
            aria-description={TOPICS_HINT}
            className="comet-body-accented self-start leading-5 text-foreground-secondary"
          >
            Topics
          </h1>
        </TooltipWrapper>
        {isRetrying && (
          <p className="comet-body-s text-muted-slate" role="status">
            Topics are busy. Retrying…
          </p>
        )}
      </div>
      <div ref={contentRef} className="flex min-h-0 flex-1 flex-col">
        {renderBody()}
      </div>
      <TopicsLogsSidebar projectId={projectId} />
    </PageBodyScrollContainer>
  );
};

export default TopicsPage;
