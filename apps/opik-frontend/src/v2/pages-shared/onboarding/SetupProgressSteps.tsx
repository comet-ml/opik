import React from "react";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import { buildDocsUrl } from "@/v2/lib/utils";

export type SetupProgress = {
  promptSent: boolean;
  connected: boolean;
  traceReceived: boolean;
  checked: boolean;
  checkTimedOut: boolean;
};

export const isSetupStarted = (progress: SetupProgress) =>
  progress.promptSent || progress.connected || progress.traceReceived;

type RowStatus = "done" | "active" | "pending";

type Row = {
  key: string;
  title: string;
  activeTitle: string;
  resolved: boolean;
  activeDetail?: React.ReactNode;
};

const TITLE_CLASS: Record<RowStatus, string> = {
  done: "comet-body-s text-foreground",
  active: "comet-body-s-accented text-primary",
  pending: "comet-body-s text-light-slate",
};

const buildRows = (progress: SetupProgress): Row[] => {
  const rows: Row[] = [
    {
      key: "connected",
      title: "Agent connected to Opik",
      activeTitle: "Waiting for your agent to connect to Opik…",
      resolved: progress.connected || progress.traceReceived,
    },
    {
      key: "trace",
      title: "Agent ran your app",
      activeTitle: "Your agent is adding tracing to your app…",
      resolved: progress.traceReceived,
      activeDetail: (
        <a
          href={buildDocsUrl("/faq", "#troubleshooting")}
          target="_blank"
          rel="noopener noreferrer"
          className="underline hover:text-foreground"
        >
          Why isn&apos;t my trace showing?
        </a>
      ),
    },
  ];

  if (progress.checked || !progress.checkTimedOut) {
    rows.push({
      key: "checked",
      title: "Agent checked the trace",
      activeTitle: "Your agent is checking the trace…",
      resolved: progress.checked,
    });
  }

  return rows;
};

const getStatuses = (rows: Row[], started: boolean): RowStatus[] => {
  const activeIndex = started ? rows.findIndex((row) => !row.resolved) : -1;

  return rows.map((row, index) => {
    if (row.resolved) return "done";
    return index === activeIndex ? "active" : "pending";
  });
};

type SetupProgressStepsProps = {
  progress: SetupProgress;
};

const SetupProgressSteps: React.FC<SetupProgressStepsProps> = ({
  progress,
}) => {
  const rows = buildRows(progress);
  const statuses = getStatuses(rows, isSetupStarted(progress));

  return (
    <div role="status" aria-live="polite">
      {rows.map((row, index) => {
        const status = statuses[index];
        const isActive = status === "active";

        return (
          <TimelineStep
            key={row.key}
            isLast={index === rows.length - 1}
            completed={status === "done"}
            pending={status === "pending"}
            compact
          >
            <div className="flex flex-col gap-0.5">
              <span className={TITLE_CLASS[status]}>
                {isActive ? row.activeTitle : row.title}
              </span>
              {isActive && row.activeDetail && (
                <span className="comet-body-xs text-muted-slate">
                  {row.activeDetail}
                </span>
              )}
            </div>
          </TimelineStep>
        );
      })}
    </div>
  );
};

export default SetupProgressSteps;
