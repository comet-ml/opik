import React, { useEffect, useMemo } from "react";
import sumBy from "lodash/sumBy";
import { StringParam, useQueryParam } from "use-query-params";
import { ProjectTopics, TopicStats } from "@/types/topics";
import { markTopicsSeen } from "@/hooks/useTopicsSeen";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import TopicsGrid from "@/v2/pages/TopicsPage/TopicsGrid";
import TopicsMap from "@/v2/pages/TopicsPage/TopicsMap/TopicsMap";
import TopicPanel from "@/v2/pages/TopicsPage/TopicPanel/TopicPanel";
import TopicPanelSheet from "@/v2/pages/TopicsPage/TopicPanel/TopicPanelSheet";
import { PANEL_ID, TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { getMapHeight } from "@/v2/pages/TopicsPage/TopicsMap/constants";
import { hasTopicsMap } from "@/v2/pages/TopicsPage/helpers/pageState";
import { pickSelectedTopic } from "@/v2/pages/TopicsPage/helpers/selection";
import {
  sortTopics,
  TOPICS_SORT_PARAM,
} from "@/v2/pages/TopicsPage/helpers/sortTopics";
import {
  getProjectQuietSince,
  getTopicTrends,
} from "@/v2/pages/TopicsPage/helpers/trend";

type TopicsReadyProps = {
  data: ProjectTopics;
  isWide: boolean;
  projectId: string;
};

const TopicsReady: React.FC<TopicsReadyProps> = ({
  data,
  isWide,
  projectId,
}) => {
  const [sort, setSort] = useQueryParam("sort", TOPICS_SORT_PARAM, {
    updateType: "replaceIn",
  });
  const [topicParam, setTopicParam] = useQueryParam("topic", StringParam, {
    updateType: "replaceIn",
  });

  const trends = useMemo(() => getTopicTrends(data), [data]);
  const quietSince = useMemo(() => getProjectQuietSince(data), [data]);
  // Other is not on the map.
  const mapTopics = useMemo(
    () =>
      sortTopics(
        data.topics.filter((topic) => topic.count > 0),
        sort,
        trends,
      ),
    [data.topics, sort, trends],
  );
  // Next to the map a topic is always selected, the first by rank by default. In the sheet only a clicked one.
  const selected = isWide
    ? pickSelectedTopic(mapTopics, topicParam)
    : mapTopics.find((topic) => topic.id === topicParam);
  // Other's traces in the window: no topic, or a topic that is no longer live.
  const otherCount = useMemo(
    () => sumBy(data.other?.series ?? [], "count"),
    [data.other],
  );

  // Showing the map clears the sidebar's Ready tag.
  const hasMap = hasTopicsMap(data);
  useEffect(() => {
    if (hasMap) markTopicsSeen(projectId);
  }, [hasMap, projectId]);

  const handleSortChange = (value: TOPICS_SORT) => {
    trackEvent(OpikEvent.TOPICS_SORT_CHANGED, {
      project_id: projectId,
      sort: value,
    });
    setSort(value);
  };

  // Only a click or the sheet's arrows: the wide layout also selects the first topic by itself. Not a click on the
  // topic already open.
  const handleTopicOpen =
    (source: "map" | "sheet_nav") => (topicId: string) => {
      if (topicId === topicParam) return;
      const index = mapTopics.findIndex((topic) => topic.id === topicId);
      trackEvent(OpikEvent.TOPICS_TOPIC_OPENED, {
        project_id: projectId,
        topic_id: topicId,
        rank: index + 1,
        is_new: mapTopics[index]?.is_new,
        sort,
        source,
      });
      setTopicParam(topicId);
    };

  const renderPanel = (topic: TopicStats) => (
    <TopicPanel
      id={PANEL_ID}
      topic={topic}
      trend={trends[topic.id]}
      position={mapTopics.indexOf(topic) + 1}
      isDefault={topic.id !== topicParam}
      sort={sort}
      projectId={projectId}
      windowFrom={data.window_from}
      labelledFrom={data.labelled_from}
      inDrawer={!isWide}
    />
  );

  return (
    <TopicsGrid isWide={isWide}>
      <TopicsMap
        topics={mapTopics}
        trends={trends}
        sort={sort}
        onSortChange={handleSortChange}
        selectedId={selected?.id}
        onSelect={handleTopicOpen("map")}
        // In the drawer layout the panel exists only while the drawer is open.
        panelId={isWide ? PANEL_ID : undefined}
        totalTraces={data.total_traces ?? 0}
        otherCount={otherCount}
        lastRunAt={data.last_run_at}
        quietSince={quietSince}
        today={data.today}
        labelledFrom={data.labelled_from}
        height={getMapHeight(isWide)}
      />
      {isWide ? (
        selected && renderPanel(selected)
      ) : (
        <TopicPanelSheet
          topics={mapTopics}
          topic={selected}
          onSelect={handleTopicOpen("sheet_nav")}
          onClose={() => setTopicParam(undefined)}
          renderPanel={renderPanel}
        />
      )}
    </TopicsGrid>
  );
};

export default TopicsReady;
