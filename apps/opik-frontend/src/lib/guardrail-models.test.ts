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
  getAttemptsInTraining,
  getHoldoutAccuracy,
  getPoliciesUsingModel,
  isModelTraining,
  isModelUsable,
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

describe("getHoldoutAccuracy", () => {
  it("is not measured without a holdout accuracy", () => {
    expect(getHoldoutAccuracy(undefined)).toEqual({ measured: false });
    expect(
      getHoldoutAccuracy(
        run("r", GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED, {
          metadata: { metrics: { rows: 20 } },
        }),
      ),
    ).toEqual({ measured: false });
  });

  it("flags an accuracy at or below the threshold as low", () => {
    const withAccuracy = (accuracy: number) =>
      run("r", GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED, {
        metadata: { metrics: { holdout: { accuracy } } },
      });

    expect(getHoldoutAccuracy(withAccuracy(0.7))).toEqual({
      measured: true,
      value: 0.7,
      isLow: true,
    });
    expect(getHoldoutAccuracy(withAccuracy(0.9)).measured).toBe(true);
    expect(getHoldoutAccuracy(withAccuracy(0.9))).toMatchObject({
      isLow: false,
    });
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
