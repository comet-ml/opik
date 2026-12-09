import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailModel,
  GuardrailPolicy,
  GuardrailTrainingDataset,
  GuardrailTrainingRun,
  GuardrailTypes,
} from "@/types/guardrails";
import { capitalizeFirstLetter, formatCount } from "@/lib/utils";
import { formatFileSize } from "@/lib/file";

/** A run that has not ended: the one the poll follows, and the one a retrain waits for. */
export const isTrainingRunInFlight = (
  status: GUARDRAIL_TRAINING_RUN_STATUS | string | undefined,
): boolean =>
  status === GUARDRAIL_TRAINING_RUN_STATUS.QUEUED ||
  status === GUARDRAIL_TRAINING_RUN_STATUS.RUNNING;

export const isModelTraining = (model: GuardrailModel): boolean =>
  isTrainingRunInFlight(model.latest_run?.status);

/** A model a rule can use: one with a serving run, its latest completed training. */
export const isModelUsable = (model: GuardrailModel): boolean =>
  Boolean(model.serving_run);

export type GuardrailModelOption = {
  value: string;
  label: string;
  /**
   * Named by the rule but not offered: deleted, or without a serving run. Kept in the list rather
   * than dropped, because falling back silently would overwrite the reference on the first save
   * and the member would never learn their configuration changed.
   */
  unavailable?: boolean;
};

/**
 * The options for a custom classifier rule's model picker: the usable models the API listed, plus
 * the model the rule already names when it is not among them. That one is marked unavailable only
 * when `modelsAreKnown`: a list that has not answered cannot say a model is gone.
 */
export const buildModelOptions = (
  usableModels: GuardrailModel[],
  savedModelId?: string,
  modelsAreKnown: boolean = true,
): GuardrailModelOption[] => {
  const options: GuardrailModelOption[] = usableModels
    .filter(isModelUsable)
    .map((model) => ({ value: model.id, label: model.name }));

  if (
    !savedModelId ||
    options.some((option) => option.value === savedModelId)
  ) {
    return options;
  }

  return [
    ...options,
    {
      value: savedModelId,
      label: savedModelId,
      ...(modelsAreKnown && { unavailable: true }),
    },
  ];
};

/** The policies whose custom classifier rule names the model: what a delete would break. */
export const getPoliciesUsingModel = (
  policies: GuardrailPolicy[],
  modelId: string,
): GuardrailPolicy[] =>
  policies.filter((policy) =>
    policy.rules.some(
      (rule) =>
        rule.type === GuardrailTypes.CUSTOM_CLASSIFIER &&
        rule.config.model_id === modelId,
    ),
  );

/**
 * What a run trained on, as one line: "300 rows · 150 yes / 150 no · 32 KB". Null when the
 * backend did not record the stats, so an older run says nothing rather than "0 rows".
 */
export const formatTrainingDataset = (
  dataset: GuardrailTrainingDataset | undefined,
): string | null => {
  if (!dataset) return null;

  return [
    formatCount(dataset.rows, "row"),
    `${dataset.rows_yes.toLocaleString()} yes / ${dataset.rows_no.toLocaleString()} no`,
    formatFileSize(dataset.bytes),
  ].join(" · ");
};

/**
 * The runs of one training as a chain: an attempt after the first trains on the dataset of the run
 * it follows, so "attempt 2 of 3" is read off the attempts that share a dataset.
 */
export const getAttemptsInTraining = (
  run: GuardrailTrainingRun,
  runs: GuardrailTrainingRun[],
): number => {
  const datasetRunId = run.metadata?.dataset_run_id ?? run.id;
  return Math.max(
    run.attempt,
    ...runs
      .filter(
        (candidate) =>
          candidate.id === datasetRunId ||
          candidate.metadata?.dataset_run_id === datasetRunId,
      )
      .map((candidate) => candidate.attempt),
  );
};

export type TrainingRunStepStatus = "done" | "active" | "pending";

export type TrainingRunStep = {
  key: "dataset" | "queue" | "training" | "ready";
  status: TrainingRunStepStatus;
  /** When the stage was reached, when the backend recorded it. */
  at?: string;
  /** The line opik-inference reported last, under the stage it describes. */
  detail?: string;
  /** For the queue stage: opik-inference has accepted the run. */
  submitted?: boolean;
};

/**
 * The stages of a run in flight, each read off a field the backend recorded rather than off the
 * clock: uploaded when the run exists, queued once opik-inference accepted it (`submitted_at`),
 * training once its status says so (`started_at` for when). Ready stays ahead: once the run ends,
 * it is no longer in flight and the runs list takes over.
 */
export const getTrainingRunSteps = (
  run: GuardrailTrainingRun,
): TrainingRunStep[] => {
  const metadata = run.metadata;
  const isRunning = run.status === GUARDRAIL_TRAINING_RUN_STATUS.RUNNING;
  const detail = metadata?.detail
    ? capitalizeFirstLetter(metadata.detail)
    : undefined;

  return [
    { key: "dataset", status: "done", at: run.created_at },
    {
      key: "queue",
      status: isRunning ? "done" : "active",
      at: metadata?.submitted_at,
      submitted: isRunning || Boolean(metadata?.submitted_at),
      ...(!isRunning && detail && { detail }),
    },
    {
      key: "training",
      status: isRunning ? "active" : "pending",
      at: metadata?.started_at,
      ...(isRunning && detail && { detail }),
    },
    { key: "ready", status: "pending" },
  ];
};
