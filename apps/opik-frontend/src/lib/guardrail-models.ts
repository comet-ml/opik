import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailModel,
  GuardrailPolicy,
  GuardrailTrainingRun,
  GuardrailTypes,
} from "@/types/guardrails";
import { GUARDRAIL_MODEL_LOW_ACCURACY_THRESHOLD } from "@/constants/guardrail-models";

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

export type HoldoutAccuracy =
  | { measured: false }
  | { measured: true; value: number; isLow: boolean };

/**
 * A run's held-out accuracy, from the metrics opik-inference reported. Absent reads as "not
 * measured": a blank reads as nothing was learned and a zero as a model that is always wrong, and
 * neither is what happened. "Low" is this product's judgement, not the platform's.
 */
export const getHoldoutAccuracy = (
  run: GuardrailTrainingRun | null | undefined,
): HoldoutAccuracy => {
  const accuracy = run?.metadata?.metrics?.holdout?.accuracy;

  if (typeof accuracy !== "number") {
    return { measured: false };
  }

  return {
    measured: true,
    value: accuracy,
    isLow: accuracy <= GUARDRAIL_MODEL_LOW_ACCURACY_THRESHOLD,
  };
};

export const formatAccuracy = (value: number): string =>
  `${Math.round(value * 100)}%`;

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
