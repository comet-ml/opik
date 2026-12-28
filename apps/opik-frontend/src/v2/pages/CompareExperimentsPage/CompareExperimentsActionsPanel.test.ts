import { describe, expect, it } from "vitest";

import {
  DATASET_ITEM_SOURCE,
  EXPERIMENT_STATUS,
  EXPERIMENT_TYPE,
  Experiment,
  ExperimentItem,
  ExperimentsCompare,
} from "@/types/datasets";
import { RunStatus } from "@/types/test-suites";
import { mapExperimentExportRows } from "./CompareExperimentsActionsPanel";

const experiment = (id: string, name = id): Experiment => ({
  id,
  name,
  dataset_id: "suite",
  dataset_name: "Suite",
  status: EXPERIMENT_STATUS.COMPLETED,
  type: EXPERIMENT_TYPE.REGULAR,
  trace_count: 2,
  created_at: "",
  last_updated_at: "",
});

const trial = (
  id: string,
  status: RunStatus,
  experimentId = "candidate",
): ExperimentItem => ({
  id,
  experiment_id: experimentId,
  dataset_item_id: "case",
  status,
  input: {},
  output: {},
  created_at: "",
  last_updated_at: "",
  assertion_results: [
    { value: "accuracy", passed: status === RunStatus.PASSED },
  ],
});

describe("pair item export", () => {
  it("exports the case verdict and both trial verdicts in either result order", () => {
    const passing = { ...trial("2", RunStatus.PASSED), trial_ordinal: 0 };
    const failing = { ...trial("1", RunStatus.FAILED), trial_ordinal: 1 };
    const row: ExperimentsCompare = {
      id: "case",
      data: {},
      source: DATASET_ITEM_SOURCE.manual,
      created_at: "",
      last_updated_at: "",
      experiment_items: [failing, passing],
      run_summaries_by_experiment: {
        baseline: { passed_runs: 2, total_runs: 2, status: RunStatus.PASSED },
        candidate: { passed_runs: 1, total_runs: 2, status: RunStatus.FAILED },
      },
    };
    const experiments = [experiment("baseline"), experiment("candidate")];

    const result = mapExperimentExportRows(
      [row],
      ["passed"],
      experiments,
      true,
    );
    const reversed = mapExperimentExportRows(
      [{ ...row, experiment_items: [passing, failing] }],
      ["passed"],
      experiments,
      true,
    );

    expect(result).toEqual(reversed);
    expect(result[0]).toMatchObject({
      "baseline.status": "passed",
      "candidate.status": "failed",
      "candidate.trial_1.status": "passed",
      "candidate.trial_1.assertion_1.result": "passed",
      "candidate.trial_2.status": "failed",
      "candidate.trial_2.assertion_1.result": "failed",
    });
  });

  it("keeps a known trial number and exports trials with missing or conflicting ordinals separately", () => {
    const known = { ...trial("2", RunStatus.FAILED), trial_ordinal: 2 };
    const unknown = trial("1", RunStatus.PASSED);
    const firstAttempt = { ...trial("3", RunStatus.PASSED), trial_ordinal: 0 };
    const secondAttempt = { ...trial("4", RunStatus.FAILED), trial_ordinal: 0 };
    const row: ExperimentsCompare = {
      id: "case",
      data: {},
      source: DATASET_ITEM_SOURCE.manual,
      created_at: "",
      last_updated_at: "",
      experiment_items: [known, secondAttempt, unknown, firstAttempt],
    };

    const [result] = mapExperimentExportRows(
      [row],
      ["passed"],
      [experiment("baseline"), experiment("candidate")],
      true,
    );

    expect(result).toMatchObject({
      "candidate.trial_3.status": RunStatus.FAILED,
      "candidate.untracked_trial_1.status": RunStatus.PASSED,
      "candidate.untracked_trial_2.status": RunStatus.FAILED,
      "candidate.untracked_trial_3.status": RunStatus.PASSED,
    });
    expect(result).not.toHaveProperty(["candidate.trial_1.status"]);
  });

  it("keeps role verdicts distinct when experiment names resemble trial keys", () => {
    const row: ExperimentsCompare = {
      id: "case",
      data: {},
      source: DATASET_ITEM_SOURCE.manual,
      created_at: "",
      last_updated_at: "",
      experiment_items: [
        {
          ...trial("baseline-trial", RunStatus.FAILED, "baseline"),
          trial_ordinal: 0,
        },
        {
          ...trial("candidate-trial", RunStatus.PASSED, "candidate"),
          trial_ordinal: 0,
        },
      ],
      run_summaries_by_experiment: {
        baseline: { passed_runs: 1, total_runs: 1, status: RunStatus.PASSED },
        candidate: { passed_runs: 0, total_runs: 1, status: RunStatus.FAILED },
      },
    };

    const result = mapExperimentExportRows(
      [row],
      ["passed"],
      [experiment("baseline", "eval"), experiment("candidate", "eval.trial_1")],
      true,
    );

    expect(result[0]).toMatchObject({
      "baseline.status": RunStatus.PASSED,
      "baseline.trial_1.status": RunStatus.FAILED,
      "candidate.status": RunStatus.FAILED,
      "candidate.trial_1.status": RunStatus.PASSED,
    });
  });
});
