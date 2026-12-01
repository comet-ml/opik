import { TagProps } from "@/ui/tag";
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

/** The tokens the optimization tables use for their status dots, so a status reads the same way. */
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

/**
 * A status the backend adds after this was written reaches the UI as its own raw string: shown as
 * the backend's word rather than a blank, and neutral rather than green or red.
 */
export const getGuardrailTrainingRunStatusLabel = (status: string): string =>
  GuardrailTrainingRunStatusLabelMap[status as GUARDRAIL_TRAINING_RUN_STATUS] ??
  status;

export const getGuardrailTrainingRunStatusColor = (status: string): string =>
  GuardrailTrainingRunStatusColorMap[status as GUARDRAIL_TRAINING_RUN_STATUS] ??
  "var(--color-gray)";

/** Keyed by label, because {@link TagCell} looks the variant up by the rendered text. */
export const GuardrailModelActiveTagVariantMap: Record<
  string,
  TagProps["variant"]
> = {
  Active: "green",
  "Not active": "gray",
};

/** The backend's limits, so the form refuses exactly what the API refuses and nothing more. */
export const GUARDRAIL_MODEL_NAME_MAX_LENGTH = 255;
export const GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH = 1000;
export const GUARDRAIL_MODEL_PROMPT_MAX_LENGTH = 10_000;

/** The defaults of guardrailsTrainingDataset in the backend's config. */
export const GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB = 50;
export const GUARDRAIL_MODEL_DATASET_MIN_ROWS = 20;
export const GUARDRAIL_MODEL_DATASET_MAX_ROWS = 50_000;
export const GUARDRAIL_MODEL_DATASET_MIN_ROWS_PER_LABEL = 5;
export const GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH = 12_000;

/**
 * Ours, not the platform's: the backend reports a run's metrics but does not gate on them, so a
 * model that scores no better than a coin flip serves like any other.
 */
export const GUARDRAIL_MODEL_LOW_ACCURACY_THRESHOLD = 0.7;

/**
 * How often a model with a run in flight is asked after. Training takes minutes, so a tighter
 * interval would only add load.
 */
export const GUARDRAIL_MODEL_POLL_INTERVAL = 5000;

export const GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE =
  "A model cannot be deleted while a policy rule uses it. Remove the rule first.";

export const GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE =
  "A model trains one run at a time. Wait for the current run to end, or cancel it.";
