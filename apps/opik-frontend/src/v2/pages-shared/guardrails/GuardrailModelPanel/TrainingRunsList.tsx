import React, { useMemo } from "react";
import { Tag } from "@/ui/tag";
import { Description } from "@/ui/description";
import Loader from "@/shared/Loader/Loader";
import { formatDate } from "@/lib/date";
import useGuardrailTrainingRunsList from "@/api/guardrail-models/useGuardrailTrainingRunsList";
import TrainingRunStatusPill from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingRunStatusPill";
import {
  formatAccuracy,
  getAttemptsInTraining,
  getHoldoutAccuracy,
  isTrainingRunInFlight,
} from "@/lib/guardrail-models";
import { GUARDRAIL_MODEL_POLL_INTERVAL } from "@/constants/guardrail-models";
import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailTrainingRun,
} from "@/types/guardrails";

/** Enough history for a few retrains and their attempts; the API pages the rest. */
const RUNS_PAGE_SIZE = 25;

type TrainingRunsListProps = {
  modelId: string;
  servingRunId?: string;
};

/**
 * The model's runs, newest first. The attempts of one training read as a chain, "attempt 2 of 3",
 * off the runs that trained on the same dataset; a run in flight shows the stage opik-inference
 * reported, and the list refetches while one is, so the chain advances without a reload.
 */
const TrainingRunsList: React.FunctionComponent<TrainingRunsListProps> = ({
  modelId,
  servingRunId,
}) => {
  const { data, isPending } = useGuardrailTrainingRunsList(
    { modelId, page: 1, size: RUNS_PAGE_SIZE },
    {
      refetchInterval: (query) =>
        query.state.data?.content.some((run) =>
          isTrainingRunInFlight(run.status),
        )
          ? GUARDRAIL_MODEL_POLL_INTERVAL
          : false,
    },
  );

  const runs = useMemo(() => data?.content ?? [], [data?.content]);

  if (isPending) {
    return <Loader className="min-h-16" />;
  }

  if (runs.length === 0) {
    return (
      <Description className="mt-1 block">No training runs yet.</Description>
    );
  }

  return (
    <ul className="mt-2 flex flex-col gap-2">
      {runs.map((run) => (
        <TrainingRunItem
          key={run.id}
          run={run}
          attempts={getAttemptsInTraining(run, runs)}
          isServing={run.id === servingRunId}
        />
      ))}
      {data && data.total > runs.length && (
        <Description className="block">
          Showing the latest {runs.length} of {data.total} runs.
        </Description>
      )}
    </ul>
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
  const accuracy = getHoldoutAccuracy(run);
  const isEnded = !isTrainingRunInFlight(run.status);
  const ended = run.status === GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED;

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
          {formatDate(run.created_at)}
          {run.finished_at && ` to ${formatDate(run.finished_at)}`}
        </span>
      </div>
      {run.status_message && (
        <p className="comet-body-xs mt-1 whitespace-pre-wrap break-words text-foreground">
          {run.status_message}
          {run.metadata?.retryable === true &&
            isEnded &&
            !ended &&
            " Retried as a new attempt."}
        </p>
      )}
      {!isEnded && run.metadata?.detail && (
        <p className="comet-body-xs mt-1 text-light-slate">
          {run.metadata.detail}
        </p>
      )}
      {ended && (
        <p className="comet-body-xs mt-1 text-light-slate">
          {run.metadata?.metrics?.rows !== undefined &&
            `${run.metadata.metrics.rows.toLocaleString()} rows. `}
          {accuracy.measured
            ? `Held-out accuracy ${formatAccuracy(accuracy.value)}.`
            : "Held-out accuracy not measured."}
        </p>
      )}
    </li>
  );
};

export default TrainingRunsList;
