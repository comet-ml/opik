import React from "react";
import TopicsGrid from "@/v2/pages/TopicsPage/TopicsGrid";
import TopicsMapSkeleton from "@/v2/pages/TopicsPage/TopicsMap/TopicsMapSkeleton";
import TopicPanelSkeleton from "@/v2/pages/TopicsPage/TopicPanel/TopicPanelSkeleton";
import { getMapHeight } from "@/v2/pages/TopicsPage/TopicsMap/constants";

// The page's layout while the topics load, so nothing jumps. On a small screen the panel waits for a click.
const TopicsPageSkeleton: React.FC<{ isWide: boolean }> = ({ isWide }) => (
  <TopicsGrid isWide={isWide} aria-busy="true" aria-label="Loading topics">
    <TopicsMapSkeleton height={getMapHeight(isWide)} />
    {isWide && <TopicPanelSkeleton />}
  </TopicsGrid>
);

export default TopicsPageSkeleton;
