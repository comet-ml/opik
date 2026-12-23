import React from "react";
import FirstRunBuilding from "@/v2/pages/TopicsPage/FirstRun/FirstRunBuilding";
import FirstRunFailed from "@/v2/pages/TopicsPage/FirstRun/FirstRunFailed";
import FirstRunFrame from "@/v2/pages/TopicsPage/FirstRun/FirstRunFrame";
import FirstRunNoTopics from "@/v2/pages/TopicsPage/FirstRun/FirstRunNoTopics";
import { FirstRunContentProps } from "@/v2/pages/TopicsPage/FirstRun/types";
import {
  FIRST_BUILD,
  FirstRunState,
  getFirstBuild,
} from "@/v2/pages/TopicsPage/helpers/firstBuild";
import { formatUpdatedAgo } from "@/v2/pages/TopicsPage/helpers/format";

const CONTENT: Record<FirstRunState, React.FC<FirstRunContentProps>> = {
  [FIRST_BUILD.building]: FirstRunBuilding,
  [FIRST_BUILD.failed]: FirstRunFailed,
  [FIRST_BUILD.noTopics]: FirstRunNoTopics,
};

const getFrameLabel = (state: FirstRunState, lastRunAt?: string) => {
  if (state === FIRST_BUILD.building) return "First run in progress";
  return lastRunAt && `Updated ${formatUpdatedAgo(lastRunAt)}`;
};

// Stands in for the map while a collecting project's first topics build, after a failed build, and after a run that
// saved no topics.
const TopicsFirstRun: React.FC<FirstRunContentProps> = ({
  data,
  buildStartedAt,
}) => {
  const state = getFirstBuild(data);
  if (!state || state === FIRST_BUILD.collecting) return null;
  const Content = CONTENT[state];

  return (
    <FirstRunFrame label={getFrameLabel(state, data.last_run_at)}>
      <Content data={data} buildStartedAt={buildStartedAt} />
    </FirstRunFrame>
  );
};

export default TopicsFirstRun;
