import React from "react";
import { ChartPie } from "lucide-react";
import { ProjectTopics } from "@/types/topics";
import FirstRunFrame from "@/v2/pages/TopicsPage/FirstRun/FirstRunFrame";
import TopicsLogsLink from "@/v2/pages/TopicsPage/TopicsLogsLink";
import { formatTraces } from "@/v2/pages/TopicsPage/helpers/format";

const FirstRunNoTopics: React.FC<{ data: ProjectTopics }> = ({ data }) => (
  <>
    <FirstRunFrame.Icon icon={ChartPie} />
    <FirstRunFrame.Title>No recurring topics yet</FirstRunFrame.Title>
    <FirstRunFrame.Text>
      <span>{"None of the "}</span>
      <span className="comet-body-xs-accented text-foreground">
        {formatTraces(data.vectors_in_window ?? 0)}
      </span>
      <span>
        {
          " from the last 30 days fit a recurring topic. This usually means requests are too varied to group, or most traces are not real requests (for example health checks, test pings or empty input)."
        }
      </span>
    </FirstRunFrame.Text>
    <TopicsLogsLink>View logs</TopicsLogsLink>
  </>
);

export default FirstRunNoTopics;
