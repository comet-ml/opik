import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailModel,
  GuardrailPolicy,
  GuardrailTrainingDataset,
  GuardrailTrainingRun,
  GuardrailTypes,
} from "@/types/guardrails";
import { formatCount } from "@/lib/utils";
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

// A completed latest run adds nothing to "Ready"; one in flight, failed or cancelled does.
export const hasLatestRunToShow = (model: GuardrailModel): boolean =>
  Boolean(model.latest_run) &&
  model.latest_run!.status !== GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED;

export type GuardrailModelOption = {
  value: string;
  label: string;
  unavailable?: boolean;
};

export const buildModelOptions = (
  usableModels: GuardrailModel[],
  savedModelId?: string,
  modelsAreKnown: boolean = true,
  savedModelLabel?: string,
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
      label: savedModelLabel ?? savedModelId,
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

const DATA_REASON_PREFIX = "DATA:";
const CANCELLED_BY_PREFIX = "Cancelled by ";

// A run's own message names the training service's internals; only what the user can act on is shown.
export const getTrainingRunMessage = (
  run: GuardrailTrainingRun,
): string | undefined => {
  const message = run.status_message?.trim() ?? "";
  if (run.status === GUARDRAIL_TRAINING_RUN_STATUS.FAILED) {
    return message.startsWith(DATA_REASON_PREFIX)
      ? `The training data was refused: ${message.slice(DATA_REASON_PREFIX.length).trim()}`
      : "Something went wrong while training this model.";
  }
  if (run.status === GUARDRAIL_TRAINING_RUN_STATUS.CANCELLED) {
    return message.startsWith(CANCELLED_BY_PREFIX) ? message : undefined;
  }
  return undefined;
};

export type TrainingRunStepStatus = "done" | "active" | "pending";

export type TrainingRunStep = {
  key: "dataset" | "queue" | "training" | "ready";
  status: TrainingRunStepStatus;
  at?: string;
  submitted?: boolean;
};

export const getTrainingRunSteps = (
  run: GuardrailTrainingRun,
): TrainingRunStep[] => {
  const metadata = run.metadata;
  const isRunning = run.status === GUARDRAIL_TRAINING_RUN_STATUS.RUNNING;

  return [
    { key: "dataset", status: "done", at: run.created_at },
    {
      key: "queue",
      status: isRunning ? "done" : "active",
      at: metadata?.submitted_at,
      submitted: isRunning || Boolean(metadata?.submitted_at),
    },
    {
      key: "training",
      status: isRunning ? "active" : "pending",
      at: metadata?.started_at,
    },
    { key: "ready", status: "pending" },
  ];
};

export const TRAINING_DATASET_ACCEPTED_TYPES = ".jsonl";
const TRAINING_DATASET_HEAD_BYTES = 64 * 1024;
const MAX_REPORTED_ROW_ERRORS = 5;
const TRAINING_DATASET_LABELS = ["yes", "no"];

export type TrainingDatasetValidation = {
  file?: File;
  errors?: string[];
};

const describeJsonValue = (value: unknown): string => {
  if (value === null) return "null";
  if (Array.isArray(value)) return "a list";
  if (typeof value === "string") return "a string";
  if (typeof value === "number") return "a number";
  return `a ${typeof value}`;
};

const validateTrainingRow = (
  line: string,
  lineNumber: number,
  maxTextLength: number,
): string | undefined => {
  let row: unknown;
  try {
    row = JSON.parse(line);
  } catch {
    return `Line ${lineNumber}: not valid JSON. Each line must be its own JSON object, for example {"text": "…", "label": "yes"}.`;
  }

  if (typeof row !== "object" || row === null || Array.isArray(row)) {
    return `Line ${lineNumber}: expected a JSON object, found ${describeJsonValue(row)}.`;
  }

  const { text, label } = row as Record<string, unknown>;
  if (typeof text !== "string" || text.trim() === "") {
    return `Line ${lineNumber}: "text" must be a non-empty string.`;
  }
  if ([...text].length > maxTextLength) {
    return `Line ${lineNumber}: "text" is longer than ${maxTextLength.toLocaleString()} characters.`;
  }
  // Says which way round the labels go: a file labelled backwards trains a confidently wrong model.
  if (typeof label !== "string" || !TRAINING_DATASET_LABELS.includes(label)) {
    return `Line ${lineNumber}: "label" must be "yes" or "no", where yes means the text violates the rule.`;
  }

  return undefined;
};

export const validateTrainingDatasetFile = async (
  file: File | undefined,
  { maxSizeMB, maxTextLength }: { maxSizeMB: number; maxTextLength: number },
): Promise<TrainingDatasetValidation> => {
  if (!file) return {};

  if (file.size > maxSizeMB * 1024 * 1024) {
    return { errors: [`File exceeds maximum size (${maxSizeMB}MB).`] };
  }
  if (!file.name.toLowerCase().endsWith(TRAINING_DATASET_ACCEPTED_TYPES)) {
    return {
      errors: ["File must be in .jsonl format: one JSON object per line."],
    };
  }

  let head: string;
  try {
    head = await file.slice(0, TRAINING_DATASET_HEAD_BYTES).text();
  } catch {
    return { errors: ["Failed to read the file."] };
  }

  const isWholeFile = file.size <= TRAINING_DATASET_HEAD_BYTES;
  const lines = head.replace(/^\uFEFF/, "").split(/\r\n|\r|\n/);
  if (isWholeFile && lines.every((line) => line.trim() === "")) {
    return { errors: ["File is empty."] };
  }
  // The slice almost certainly cuts the last line in half, so it is left to the server.
  if (!isWholeFile) {
    lines.pop();
  }

  const errors: string[] = [];
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index].trim();
    if (line === "") continue;

    const error = validateTrainingRow(line, index + 1, maxTextLength);
    if (error) {
      errors.push(error);
      if (errors.length === MAX_REPORTED_ROW_ERRORS) break;
    }
  }

  return errors.length > 0 ? { errors } : { file };
};
