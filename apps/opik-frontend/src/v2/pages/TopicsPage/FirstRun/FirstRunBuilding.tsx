import React from "react";
import FirstBuildSteps from "@/v2/pages/TopicsPage/FirstRun/FirstBuildSteps";
import FirstRunFrame from "@/v2/pages/TopicsPage/FirstRun/FirstRunFrame";
import { FirstRunContentProps } from "@/v2/pages/TopicsPage/FirstRun/types";
import TracesProgress from "@/v2/pages/TopicsPage/TracesProgress";
import { formatTraces } from "@/v2/pages/TopicsPage/helpers/format";

const FirstRunBuilding: React.FC<FirstRunContentProps> = ({
  data,
  buildStartedAt,
}) => {
  const { vectors_in_window: vectors, min_vectors: minVectors } = data;
  const hasProgress = vectors !== undefined && minVectors !== undefined;

  return (
    <>
      <FirstRunFrame.Title>Building your first topics</FirstRunFrame.Title>
      <FirstRunFrame.Text>
        {!data.last_run_at && hasProgress
          ? `This project just reached ${formatTraces(minVectors)}. Topics is reading them, grouping similar requests and naming each group. It can take up to 20 minutes, and you can leave this page.`
          : "Topics is reading this project's traces, grouping similar requests and naming each group. It can take up to 20 minutes, and you can leave this page."}
      </FirstRunFrame.Text>
      {hasProgress && (
        <TracesProgress traces={vectors} minTraces={minVectors} />
      )}
      <FirstBuildSteps traces={vectors} startedAt={buildStartedAt} />
    </>
  );
};

export default FirstRunBuilding;
