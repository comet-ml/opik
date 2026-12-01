import React from "react";
import { useTheme } from "@/contexts/theme-provider";
import { THEME_MODE } from "@/constants/theme";
import TracesProgress from "@/v2/pages/TopicsPage/TracesProgress";
import {
  formatTraceCount,
  formatTraces,
} from "@/v2/pages/TopicsPage/helpers/format";
import sampleMapLightUrl from "/images/topics-sample-map-light.svg";
import sampleMapDarkUrl from "/images/topics-sample-map-dark.svg";

const TITLE = "See what users ask your agent to do";

type TopicsEmptyStateProps = {
  // Traces in the last 30 days, against what topics need.
  traces: number;
  minTraces: number;
  // A project that had topics and now has too few traces in the window: the map shows again past the threshold.
  lowTraffic?: boolean;
};

// Before a project has enough traces for its first topics, and when a project with topics drops under that number.
const TopicsEmptyState: React.FC<TopicsEmptyStateProps> = ({
  traces,
  minTraces,
  lowTraffic = false,
}) => {
  const { themeMode } = useTheme();

  return (
    <div className="flex flex-1 flex-col items-center justify-center px-4 py-10">
      {/* As in the design: the block is centred with 64 px of room under the note, so it sits above the middle. */}
      <div className="flex w-full max-w-[480px] flex-col items-center gap-6 pb-16 text-center">
        <div className="flex flex-col gap-3">
          <h2 className="comet-body-accented leading-5 text-foreground-secondary">
            {TITLE}
          </h2>
          <p className="comet-body-s text-muted-slate">
            Topics groups the last 30 days of user requests into up to 10
            topics, with traffic and trend for each.
          </p>
        </div>
        <img
          src={
            themeMode === THEME_MODE.DARK ? sampleMapDarkUrl : sampleMapLightUrl
          }
          alt=""
          // The 454x204 picture sits in a 226 px box.
          className="max-w-full py-[11px]"
        />
        <TracesProgress traces={traces} minTraces={minTraces} variant="wide" />
        <p className="comet-body-xs text-muted-slate">
          {lowTraffic
            ? `This project has fewer than ${formatTraces(minTraces)} in the last 30 days. Topics will show again once it has ${formatTraceCount(minTraces)}.`
            : `Nothing to set up. Your first topics will appear automatically once this project has ${formatTraces(minTraces)}, and refresh every day after that.`}
        </p>
      </div>
    </div>
  );
};

export default TopicsEmptyState;
