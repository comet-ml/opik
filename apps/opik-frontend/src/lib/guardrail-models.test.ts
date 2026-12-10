import { describe, expect, it } from "vitest";

import {
  GUARDRAIL_EXECUTION_SCOPE,
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailModel,
  GuardrailPolicy,
  GuardrailTrainingRun,
  GuardrailTypes,
} from "@/types/guardrails";
import {
  buildModelOptions,
  formatTrainingDataset,
  getAttemptsInTraining,
  getPoliciesUsingModel,
  getTrainingRunMessage,
  getTrainingRunSteps,
  isModelTraining,
  isModelUsable,
  validateTrainingDatasetFile,
} from "./guardrail-models";

const run = (
  id: string,
  status: GUARDRAIL_TRAINING_RUN_STATUS,
  patch: Partial<GuardrailTrainingRun> = {},
): GuardrailTrainingRun => ({
  id,
  model_id: "model-1",
  status,
  attempt: 1,
  created_at: "2026-12-01T10:00:00Z",
  created_by: "admin",
  last_updated_at: "2026-12-01T10:00:00Z",
  last_updated_by: "admin",
  ...patch,
});

const model = (
  id: string,
  patch: Partial<GuardrailModel> = {},
): GuardrailModel => ({
  id,
  name: `model-${id}`,
  config: { version: 1, prompt: "Does the text promise a refund?" },
  created_at: "2026-12-01T10:00:00Z",
  created_by: "admin",
  last_updated_at: "2026-12-01T10:00:00Z",
  last_updated_by: "admin",
  ...patch,
});

const COMPLETED = run("run-1", GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED);

describe("isModelUsable and isModelTraining", () => {
  it("reads usable off the serving run and training off the latest run", () => {
    const retraining = model("1", {
      serving_run: COMPLETED,
      latest_run: run("run-2", GUARDRAIL_TRAINING_RUN_STATUS.RUNNING),
    });

    expect(isModelUsable(retraining)).toBe(true);
    expect(isModelTraining(retraining)).toBe(true);
    expect(isModelUsable(model("2", { latest_run: COMPLETED }))).toBe(false);
    expect(
      isModelTraining(
        model("3", {
          latest_run: run("r", GUARDRAIL_TRAINING_RUN_STATUS.FAILED),
        }),
      ),
    ).toBe(false);
  });
});

describe("buildModelOptions", () => {
  const usable = model("1", { serving_run: COMPLETED });
  const training = model("2", {
    latest_run: run("run-2", GUARDRAIL_TRAINING_RUN_STATUS.RUNNING),
  });

  it("offers only the models with a serving run", () => {
    expect(buildModelOptions([usable, training])).toEqual([
      { value: "1", label: "model-1" },
    ]);
  });

  it("keeps the model the rule names, marked unavailable, when the list does not offer it", () => {
    expect(buildModelOptions([usable], "2")).toEqual([
      { value: "1", label: "model-1" },
      { value: "2", label: "2", unavailable: true },
    ]);
    expect(buildModelOptions([usable], "2", true, "refunds")).toContainEqual({
      value: "2",
      label: "refunds",
      unavailable: true,
    });
  });

  it("does not call a model unavailable while the list is unknown", () => {
    expect(buildModelOptions([], "2", false)).toEqual([
      { value: "2", label: "2" },
    ]);
  });
});

describe("getPoliciesUsingModel", () => {
  const policy = (
    id: string,
    config: { prompt: string } | { model_id: string },
  ): GuardrailPolicy => ({
    id,
    name: `policy-${id}`,
    execution_scope: GUARDRAIL_EXECUTION_SCOPE.ON_REQUEST,
    rules: [{ type: GuardrailTypes.CUSTOM_CLASSIFIER, config }],
    created_at: "2026-12-01T10:00:00Z",
    created_by: "admin",
    last_updated_at: "2026-12-01T10:00:00Z",
    last_updated_by: "admin",
  });

  it("matches the model rules naming the model, not the prompt rules", () => {
    const policies = [
      policy("a", { model_id: "1" }),
      policy("b", { prompt: "1" }),
      policy("c", { model_id: "2" }),
    ];

    expect(getPoliciesUsingModel(policies, "1").map((p) => p.id)).toEqual([
      "a",
    ]);
  });
});

describe("formatTrainingDataset", () => {
  it("reads the rows, the labels and the size as one line", () => {
    expect(
      formatTrainingDataset({
        rows: 300,
        rows_yes: 150,
        rows_no: 150,
        bytes: 32 * 1024,
      }),
    ).toBe("300 rows · 150 yes / 150 no · 32 KB");
    expect(
      formatTrainingDataset({ rows: 1, rows_yes: 1, rows_no: 0, bytes: 40 }),
    ).toBe("1 row · 1 yes / 0 no · 40 B");
  });

  it("says nothing for a run recorded before the stats, never zero", () => {
    expect(formatTrainingDataset(undefined)).toBeNull();
    expect(
      formatTrainingDataset(
        run("r", GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED).metadata?.dataset,
      ),
    ).toBeNull();
  });
});

describe("getAttemptsInTraining", () => {
  it("counts the attempts that share a dataset", () => {
    const first = run("run-1", GUARDRAIL_TRAINING_RUN_STATUS.FAILED);
    const second = run("run-2", GUARDRAIL_TRAINING_RUN_STATUS.FAILED, {
      attempt: 2,
      metadata: { dataset_run_id: "run-1" },
    });
    const other = run("run-3", GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED);
    const runs = [other, second, first];

    expect(getAttemptsInTraining(first, runs)).toBe(2);
    expect(getAttemptsInTraining(second, runs)).toBe(2);
    expect(getAttemptsInTraining(other, runs)).toBe(1);
  });
});

describe("getTrainingRunSteps", () => {
  it("marks the stage the run is in, and never carries the training service's live line", () => {
    const steps = getTrainingRunSteps(
      run("run-1", GUARDRAIL_TRAINING_RUN_STATUS.RUNNING, {
        metadata: { detail: "Loading the base model" },
      }),
    );

    expect(steps.map(({ status }) => status)).toEqual([
      "done",
      "done",
      "active",
      "pending",
    ]);
    expect(JSON.stringify(steps)).not.toContain("base model");
  });

  it("does not call a run queued on opik-inference before it accepted it", () => {
    const [, queue] = getTrainingRunSteps(
      run("run-1", GUARDRAIL_TRAINING_RUN_STATUS.QUEUED),
    );
    expect(queue).toMatchObject({ status: "active", submitted: false });
  });
});

const LIMITS = { maxSizeMB: 50, maxTextLength: 20 };

const jsonl = (rows: string[], name = "train.jsonl") =>
  new File([rows.join("\n")], name, { type: "application/octet-stream" });

describe("validateTrainingDatasetFile", () => {
  it("accepts rows of text and a yes/no label, blank lines and a BOM included", async () => {
    const file = new File(
      [
        "\uFEFF",
        '{"text": "refund now", "label": "yes"}\r\n',
        "\n",
        '{"text": "hello", "label": "no"}',
      ],
      "train.jsonl",
    );

    await expect(validateTrainingDatasetFile(file, LIMITS)).resolves.toEqual({
      file,
    });
  });

  it("refuses a file that is not .jsonl before reading it", async () => {
    const result = await validateTrainingDatasetFile(
      jsonl(['{"text": "a", "label": "yes"}'], "train.csv"),
      LIMITS,
    );

    expect(result.errors).toEqual([
      "File must be in .jsonl format: one JSON object per line.",
    ]);
  });

  it.each([
    [
      "not json",
      'Line 1: not valid JSON. Each line must be its own JSON object, for example {"text": "…", "label": "yes"}.',
    ],
    ['["a"]', "Line 1: expected a JSON object, found a list."],
    [
      '{"text": "", "label": "yes"}',
      'Line 1: "text" must be a non-empty string.',
    ],
    [
      '{"text": "' + "x".repeat(21) + '", "label": "yes"}',
      'Line 1: "text" is longer than 20 characters.',
    ],
    [
      '{"text": "a", "label": true}',
      'Line 1: "label" must be "yes" or "no", where yes means the text violates the rule.',
    ],
    [
      '{"text": "a"}',
      'Line 1: "label" must be "yes" or "no", where yes means the text violates the rule.',
    ],
  ])("reports the row %s with its line number", async (row, message) => {
    const result = await validateTrainingDatasetFile(jsonl([row]), LIMITS);

    expect(result.file).toBeUndefined();
    expect(result.errors).toEqual([message]);
  });

  it("reports at most five rows, numbered from the start of the file", async () => {
    const rows = Array.from({ length: 8 }, () => "bad");
    const result = await validateTrainingDatasetFile(jsonl(rows), LIMITS);

    expect(result.errors).toHaveLength(5);
    expect(result.errors?.[4]).toMatch(/^Line 5:/);
  });

  it("refuses an empty file and a file over the size limit", async () => {
    await expect(
      validateTrainingDatasetFile(jsonl(["", " "]), LIMITS),
    ).resolves.toEqual({ errors: ["File is empty."] });
    await expect(
      validateTrainingDatasetFile(jsonl(["x".repeat(2 * 1024 * 1024)]), {
        ...LIMITS,
        maxSizeMB: 1,
      }),
    ).resolves.toEqual({ errors: ["File exceeds maximum size (1MB)."] });
  });
});

describe("getTrainingRunMessage", () => {
  const ended = (
    status: GUARDRAIL_TRAINING_RUN_STATUS,
    status_message?: string,
  ) => run("run-1", status, { status_message });

  it("keeps a data problem the user can fix, and hides every other failure's internals", () => {
    expect(
      getTrainingRunMessage(
        ended(
          GUARDRAIL_TRAINING_RUN_STATUS.FAILED,
          "DATA: 3 rows have no label",
        ),
      ),
    ).toBe("The training data was refused: 3 rows have no label");
    for (const internal of [
      "the base model gemma does not fit in this GPU's free memory",
      "Lost by opik-inference: it stopped reporting the run",
      undefined,
    ]) {
      expect(
        getTrainingRunMessage(
          ended(GUARDRAIL_TRAINING_RUN_STATUS.FAILED, internal),
        ),
      ).toBe("Something went wrong while training this model.");
    }
  });

  it("says who cancelled a run, and nothing else about a cancel or a success", () => {
    expect(
      getTrainingRunMessage(
        ended(GUARDRAIL_TRAINING_RUN_STATUS.CANCELLED, "Cancelled by admin"),
      ),
    ).toBe("Cancelled by admin");
    expect(
      getTrainingRunMessage(
        ended(
          GUARDRAIL_TRAINING_RUN_STATUS.CANCELLED,
          "Cancelled on opik-inference",
        ),
      ),
    ).toBeUndefined();
    expect(
      getTrainingRunMessage(ended(GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED)),
    ).toBeUndefined();
  });
});
