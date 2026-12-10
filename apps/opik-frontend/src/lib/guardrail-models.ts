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

export const isTrainingRunInFlight = (
  status: GUARDRAIL_TRAINING_RUN_STATUS | string | undefined,
): boolean =>
  status === GUARDRAIL_TRAINING_RUN_STATUS.QUEUED ||
  status === GUARDRAIL_TRAINING_RUN_STATUS.RUNNING;

export const isModelTraining = (model: GuardrailModel): boolean =>
  isTrainingRunInFlight(model.latest_run?.status);

export const isModelUsable = (model: GuardrailModel): boolean =>
  Boolean(model.serving_run);

export type GuardrailModelOption = {
  value: string;
  label: string;
  unavailable?: boolean;
};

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
  at?: string;
  detail?: string;
  submitted?: boolean;
};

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
