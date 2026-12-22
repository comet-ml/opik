import { GUARDRAIL_TRAINING_RUN_STATUS } from "@/types/guardrails";

export const GuardrailTrainingRunStatusLabelMap: Record<
  GUARDRAIL_TRAINING_RUN_STATUS,
  string
> = {
  [GUARDRAIL_TRAINING_RUN_STATUS.QUEUED]: "Queued",
  [GUARDRAIL_TRAINING_RUN_STATUS.RUNNING]: "Training",
  [GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED]: "Completed",
  [GUARDRAIL_TRAINING_RUN_STATUS.FAILED]: "Failed",
  [GUARDRAIL_TRAINING_RUN_STATUS.CANCELLED]: "Cancelled",
};

export const GuardrailTrainingRunStatusColorMap: Record<
  GUARDRAIL_TRAINING_RUN_STATUS,
  string
> = {
  [GUARDRAIL_TRAINING_RUN_STATUS.QUEUED]: "var(--color-yellow)",
  [GUARDRAIL_TRAINING_RUN_STATUS.RUNNING]: "var(--color-yellow)",
  [GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED]: "var(--color-green)",
  [GUARDRAIL_TRAINING_RUN_STATUS.FAILED]: "var(--color-red)",
  [GUARDRAIL_TRAINING_RUN_STATUS.CANCELLED]: "hsl(var(--light-slate))",
};

export const getGuardrailTrainingRunStatusLabel = (status: string): string =>
  GuardrailTrainingRunStatusLabelMap[status as GUARDRAIL_TRAINING_RUN_STATUS] ??
  status;

export const getGuardrailTrainingRunStatusColor = (status: string): string =>
  GuardrailTrainingRunStatusColorMap[status as GUARDRAIL_TRAINING_RUN_STATUS] ??
  "var(--color-gray)";

export const GUARDRAIL_MODEL_NAME_MAX_LENGTH = 255;
export const GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH = 1000;
export const GUARDRAIL_MODEL_PROMPT_MAX_LENGTH = 10_000;

export const GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB = 10;
export const GUARDRAIL_MODEL_DATASET_MIN_ROWS = 20;
export const GUARDRAIL_MODEL_DATASET_MAX_ROWS = 5_000;
export const GUARDRAIL_MODEL_DATASET_MIN_ROWS_PER_LABEL = 5;
export const GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH = 12_000;

export const GUARDRAIL_MODEL_POLL_INTERVAL = 5000;

export const GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE =
  "A model cannot be deleted while a policy rule uses it. Remove the rule first.";

export const GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE =
  "A model trains one run at a time. Wait for the current run to end, or cancel it.";
