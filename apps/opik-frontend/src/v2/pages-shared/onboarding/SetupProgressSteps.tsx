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

type RowStatus = "done" | "active" | "pending" | "warning";

type Row = {
  key: string;
  status: RowStatus;
  title: string;
  activeTitle: string;
  detail?: React.ReactNode;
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
  const started =
    progress.promptSent || progress.connected || progress.traceReceived;

  const rows: Omit<Row, "status">[] = [];
  const resolved: boolean[] = [];
  const warnings: boolean[] = [];

  rows.push({
    key: "connected",
    title: "Agent connected to Opik",
    activeTitle: "Waiting for your agent to connect to Opik…",
  });
  resolved.push(progress.connected || progress.traceReceived);
  warnings.push(false);

  rows.push({
    key: "trace",
    title: "Agent ran your app",
    activeTitle: "Your agent is adding tracing to your app…",
    detail: (
      <a
        href={buildDocsUrl("/faq", "#troubleshooting")}
        target="_blank"
        rel="noopener noreferrer"
        className="underline hover:text-foreground"
      >
        Why isn&apos;t my trace showing?
      </a>
    ),
  });
  resolved.push(progress.traceReceived);
  warnings.push(false);

  rows.push(
    progress.llmMissing
      ? {
          key: "llm",
          title: "No LLM calls in the trace",
          activeTitle: "",
          detail:
            "Ask your agent to add the Opik integration for your LLM provider.",
        }
      : {
          key: "llm",
          title: "LLM calls captured",
          activeTitle: "Looking for LLM calls in the trace…",
          detail: progress.llmCalls
            ? describeLlmCalls(progress.llmCalls)
            : undefined,
        },
  );
  resolved.push(Boolean(progress.llmCalls) || progress.llmMissing);
  warnings.push(progress.llmMissing);

  if (!progress.checkTimedOut || progress.checked) {
    rows.push({
      key: "checked",
      title: "Agent checked the trace",
      activeTitle: "Your agent is checking the trace…",
    });
    resolved.push(progress.checked);
    warnings.push(false);
  }

  const activeIndex = started ? resolved.indexOf(false) : -1;

  return rows.map((row, index) => {
    let status: RowStatus = "pending";
    if (warnings[index]) status = "warning";
    else if (resolved[index]) status = "done";
    else if (index === activeIndex) status = "active";
    return { ...row, status };
  });
};

const TITLE_CLASS: Record<RowStatus, string> = {
  done: "comet-body-s text-foreground",
  active: "comet-body-s-accented text-primary",
  pending: "comet-body-s text-light-slate",
  warning: "comet-body-s-accented text-foreground",
};

type SetupProgressStepsProps = {
  progress: SetupProgress;
};

const SetupProgressSteps: React.FC<SetupProgressStepsProps> = ({
  progress,
}) => {
  const rows = buildRows(progress);

  return (
    <>
      {rows.map((row, index) => {
        const showDetail =
          row.detail &&
          (row.key === "trace"
            ? row.status === "active"
            : row.status !== "pending");

        return (
          <TimelineStep
            key={row.key}
            isLast={index === rows.length - 1}
            completed={row.status === "done"}
            pending={row.status === "pending"}
            warning={row.status === "warning"}
            compact
          >
            <div className="flex flex-col gap-0.5">
              <span className={TITLE_CLASS[row.status]}>
                {row.status === "active" ? row.activeTitle : row.title}
              </span>
              {showDetail && (
                <span className="comet-body-xs text-muted-slate">
                  {row.detail}
                </span>
              )}
            </div>
          </TimelineStep>
        );
      })}
    </>
  );
};

export default SetupProgressSteps;
