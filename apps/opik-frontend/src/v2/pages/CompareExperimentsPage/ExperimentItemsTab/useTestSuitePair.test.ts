import { describe, expect, it } from "vitest";

import {
  EVALUATION_METHOD,
  EXPERIMENT_STATUS,
  EXPERIMENT_TYPE,
  Experiment,
} from "@/types/datasets";
import { getPairOptions } from "./useTestSuitePair";

const experiment = (
  id: string,
  overrides: Partial<Experiment> = {},
): Experiment => ({
  id,
  name: id,
  dataset_id: "suite",
  dataset_name: "Suite",
  dataset_version_id: "version-1",
  evaluation_method: EVALUATION_METHOD.TEST_SUITE,
  status: EXPERIMENT_STATUS.COMPLETED,
  type: EXPERIMENT_TYPE.REGULAR,
  trace_count: 0,
  created_at: "",
  last_updated_at: "",
  ...overrides,
});

describe("getPairOptions", () => {
  it("defaults to the comparison order and preserves an explicit reversal", () => {
    const experiments = [experiment("a"), experiment("b")];
    const defaultPair = getPairOptions(["b", "a"], experiments);
    const reversedPair = getPairOptions(["b", "a"], experiments, "a", "b");

    expect([defaultPair.baseline?.id, defaultPair.candidate?.id]).toEqual([
      "b",
      "a",
    ]);
    expect([reversedPair.baseline?.id, reversedPair.candidate?.id]).toEqual([
      "a",
      "b",
    ]);
  });

  it("keeps only completed suite experiments on the baseline version", () => {
    const experiments = [
      experiment("regular", { evaluation_method: EVALUATION_METHOD.DATASET }),
      experiment("other-version", { dataset_version_id: "version-2" }),
      experiment("running", { status: EXPERIMENT_STATUS.RUNNING }),
      experiment("ready-a"),
      experiment("ready-b"),
    ];
    const result = getPairOptions(
      experiments.map(({ id }) => id),
      experiments,
    );

    expect(result.baselines.map(({ id }) => id)).toEqual([
      "ready-a",
      "ready-b",
    ]);
    expect(result.baseline?.id).toBe("ready-a");
    expect(result.candidates.map(({ id }) => id)).toEqual(["ready-b"]);
    expect(result.candidate?.id).toBe("ready-b");
  });

  it("preserves a valid pair even when it is not the default", () => {
    const experiments = [experiment("a"), experiment("b"), experiment("c")];

    const result = getPairOptions(["a", "b", "c"], experiments, "c", "a");

    expect(result.status).toBe("ready");
    expect([result.baseline?.id, result.candidate?.id]).toEqual(["c", "a"]);
  });

  it.each([
    ["missing", "b"],
    ["a", "missing"],
    ["a", "a"],
    ["a", undefined],
    [undefined, "b"],
  ])(
    "leaves an unresolved explicit pair inactive (%s, %s)",
    (baseline, candidate) => {
      const experiments = [experiment("a"), experiment("b"), experiment("c")];

      const result = getPairOptions(
        ["a", "b", "c"],
        experiments,
        baseline,
        candidate,
      );

      expect(result.status).toBe("unavailable");
      expect(result.candidate).toBeUndefined();
    },
  );

  it("keeps the requested pair pending while experiment metadata is loading", () => {
    const experiments = [experiment("a"), experiment("b")];

    const loading = getPairOptions(
      ["a", "b", "c"],
      experiments,
      "c",
      "a",
      true,
    );
    const loaded = getPairOptions(
      ["a", "b", "c"],
      [...experiments, experiment("c")],
      "c",
      "a",
    );

    expect(loading.status).toBe("loading");
    expect(loading.baseline).toBeUndefined();
    expect(loaded.status).toBe("ready");
    expect([loaded.baseline?.id, loaded.candidate?.id]).toEqual(["c", "a"]);
  });
});
