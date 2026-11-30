import React from "react";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import { buildDocsUrl } from "@/v2/lib/utils";
import { formatCost } from "@/lib/money";
import { formatNumberInK } from "@/lib/utils";
import { PROVIDERS } from "@/constants/providers";
import { PROVIDER_TYPE } from "@/types/providers";

export type LlmCallsSummary = {
  count: number;
  providers: PROVIDER_TYPE[];
  tokens: number;
  cost: number;
};

export type SetupProgress = {
  promptSent: boolean;
  connected: boolean;
  traceReceived: boolean;
  llmCalls: LlmCallsSummary | null;
  llmMissing: boolean;
  checked: boolean;
  checkTimedOut: boolean;
};

export const isSetupStarted = (progress: SetupProgress) =>
  progress.promptSent || progress.connected || progress.traceReceived;

type RowStatus = "done" | "active" | "pending" | "warning";

type Row = {
  key: string;
  title: string;
  activeTitle?: string;
  resolved: boolean;
  warning?: boolean;
  activeDetail?: React.ReactNode;
  resolvedDetail?: React.ReactNode;
};

const TITLE_CLASS: Record<RowStatus, string> = {
  done: "comet-body-s text-foreground",
  active: "comet-body-s-accented text-primary",
  pending: "comet-body-s text-light-slate",
  warning: "comet-body-s-accented text-foreground",
};

const describeLlmCalls = ({
  count,
  providers,
  tokens,
  cost,
}: LlmCallsSummary) =>
  [
    providers
      .map((provider) => PROVIDERS[provider]?.label ?? provider)
      .join(", "),
    `${count} ${count === 1 ? "call" : "calls"}`,
    tokens > 0 ? `${formatNumberInK(tokens)} tokens` : "",
    cost > 0 ? formatCost(cost) : "",
  ]
    .filter(Boolean)
    .join(" · ");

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
    progress.llmMissing
      ? {
          key: "llm",
          title: "No LLM calls in the trace",
          resolved: true,
          warning: true,
          resolvedDetail:
            "Ask your agent to add the Opik integration for your LLM provider.",
        }
      : {
          key: "llm",
          title: "LLM calls captured",
          activeTitle: "Looking for LLM calls in the trace…",
          resolved: Boolean(progress.llmCalls),
          resolvedDetail:
            progress.llmCalls && describeLlmCalls(progress.llmCalls),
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
    if (row.warning) return "warning";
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
    <>
      {rows.map((row, index) => {
        const status = statuses[index];
        const isActive = status === "active";
        const detail = isActive
          ? row.activeDetail
          : status !== "pending" && row.resolvedDetail;

        return (
          <TimelineStep
            key={row.key}
            isLast={index === rows.length - 1}
            completed={status === "done"}
            pending={status === "pending"}
            warning={status === "warning"}
            compact
          >
            <div className="flex flex-col gap-0.5">
              <span className={TITLE_CLASS[status]}>
                {isActive ? row.activeTitle : row.title}
              </span>
              {detail && (
                <span className="comet-body-xs text-muted-slate">{detail}</span>
              )}
            </div>
          </TimelineStep>
        );
      })}
    </>
  );
};

export default SetupProgressSteps;
