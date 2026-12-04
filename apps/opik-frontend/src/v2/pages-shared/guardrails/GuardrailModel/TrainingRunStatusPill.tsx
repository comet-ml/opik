import React from "react";
import { Loader2 } from "lucide-react";

import StatusDotPill from "@/shared/StatusDotPill/StatusDotPill";
import TrainingElapsed from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingElapsed";
import { GuardrailTrainingRun } from "@/types/guardrails";
import {
  getGuardrailTrainingRunStatusColor,
  getGuardrailTrainingRunStatusLabel,
} from "@/constants/guardrail-models";
import { isTrainingRunInFlight } from "@/lib/guardrail-models";

type TrainingRunStatusPillProps = {
  run: GuardrailTrainingRun;
  className?: string;
};

/**
 * A run's status as the dot pill the optimization tables use, with a spinner and how long it has
 * been going while it is in flight. Indeterminate on purpose: opik-inference reports a stage, not
 * a fraction, and a bar drawn from an assumed duration would be an invented number.
 */
const TrainingRunStatusPill: React.FunctionComponent<
  TrainingRunStatusPillProps
> = ({ run, className }) => {
  const isInFlight = isTrainingRunInFlight(run.status);

  return (
    <span className={className ?? "inline-flex items-center gap-2"}>
      <StatusDotPill dotColor={getGuardrailTrainingRunStatusColor(run.status)}>
        {getGuardrailTrainingRunStatusLabel(run.status)}
      </StatusDotPill>
      {isInFlight && (
        <>
          <Loader2 className="size-3 shrink-0 animate-spin text-light-slate" />
          <TrainingElapsed
            startedAt={run.metadata?.started_at ?? run.created_at}
            className="comet-body-xs shrink-0 text-light-slate"
          />
        </>
      )}
    </span>
  );
};

export default TrainingRunStatusPill;
