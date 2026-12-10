import React, { useMemo } from "react";
import { Tag } from "@/ui/tag";
import { Description } from "@/ui/description";
import Loader from "@/shared/Loader/Loader";
import { formatDate } from "@/lib/date";
import useGuardrailTrainingRunsList from "@/api/guardrail-models/useGuardrailTrainingRunsList";
import TrainingRunStatusPill from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingRunStatusPill";
import TrainingRunDataset from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingRunDataset";
import {
  getAttemptsInTraining,
  getTrainingRunMessage,
  isTrainingRunInFlight,
} from "@/lib/guardrail-models";
import { GuardrailTrainingRun } from "@/types/guardrails";

const RUNS_PAGE_SIZE = 25;

type TrainingRunsListProps = {
  modelId: string;
  servingRunId?: string;
};

const TrainingRunsList: React.FunctionComponent<TrainingRunsListProps> = ({
  modelId,
  servingRunId,
}) => {
  const { data, isPending } = useGuardrailTrainingRunsList({
    modelId,
    page: 1,
    size: RUNS_PAGE_SIZE,
  });

  const runs = useMemo(() => data?.content ?? [], [data?.content]);
  // The run in flight has its own card at the top of the panel.
  const endedRuns = useMemo(
    () => runs.filter((run) => !isTrainingRunInFlight(run.status)),
    [runs],
  );

  if (isPending) {
    return <Loader className="min-h-16" />;
  }

  if (endedRuns.length === 0) {
    return (
      <Description className="mt-1 block">No run has ended yet.</Description>
    );
  }

  return (
    <>
      <ul className="mt-2 flex flex-col gap-2">
        {endedRuns.map((run) => (
          <TrainingRunItem
            key={run.id}
            run={run}
            attempts={getAttemptsInTraining(run, runs)}
            isServing={run.id === servingRunId}
          />
        ))}
      </ul>
      {data && data.total > runs.length && (
        <Description className="mt-2 block">
          Showing the latest {runs.length} of {data.total} runs.
        </Description>
      )}
    </>
  );
};

type TrainingRunItemProps = {
  run: GuardrailTrainingRun;
  attempts: number;
  isServing: boolean;
};

const TrainingRunItem: React.FunctionComponent<TrainingRunItemProps> = ({
  run,
  attempts,
  isServing,
}) => {
  const message = getTrainingRunMessage(run);

  return (
    <li className="rounded-md border border-border px-3 py-2">
      <div className="flex flex-wrap items-center gap-2">
        <TrainingRunStatusPill run={run} />
        {attempts > 1 && (
          <span className="comet-body-xs text-light-slate">
            Attempt {run.attempt} of {attempts}
          </span>
        )}
        {isServing && (
          <Tag size="sm" variant="green">
            Serving
          </Tag>
        )}
        <span className="comet-body-xs ml-auto text-light-slate">
          <span>{formatDate(run.created_at)}</span>
          {run.finished_at && <span> to {formatDate(run.finished_at)}</span>}
        </span>
      </div>
      {message && (
        <p className="comet-body-xs mt-1 whitespace-pre-wrap break-words text-foreground">
          {message}
        </p>
      )}
      {run.attempt < attempts && (
        <p className="comet-body-xs mt-1 text-light-slate">
          Retried as attempt {run.attempt + 1}.
        </p>
      )}
      <TrainingRunDataset run={run} className="mt-1.5" />
    </li>
  );
};

export default TrainingRunsList;
