import { useMemo } from "react";
import {
  ArrayParam,
  NumberParam,
  StringParam,
  useQueryParams,
} from "use-query-params";

import { ExperimentPairRequest } from "@/api/datasets/useCompareExperimentsList";
import { isTestSuiteExperiment } from "@/lib/experiments";
import { EXPERIMENT_STATUS, Experiment } from "@/types/datasets";

const PAIR_QUERY_PARAMS = {
  baseline: StringParam,
  candidate: StringParam,
  pairView: StringParam,
  page: NumberParam,
  row: StringParam,
  trace: StringParam,
  span: StringParam,
  expandedCommentSections: ArrayParam,
};

type ItemsView = "experiments" | ExperimentPairRequest["view"];

const getVersionId = (experiment?: Experiment) =>
  experiment?.dataset_version_id ?? experiment?.dataset_version_summary?.id;

export const getPairOptions = (
  experimentIds: string[],
  experiments: Experiment[] | undefined,
  requestedBaseline?: string | null,
  requestedCandidate?: string | null,
  isLoading = experiments === undefined,
) => {
  const ordered = experimentIds.flatMap((id) => {
    const experiment = experiments?.find((entry) => entry.id === id);
    return isTestSuiteExperiment(experiment) &&
      experiment.status === EXPERIMENT_STATUS.COMPLETED &&
      getVersionId(experiment)
      ? [experiment]
      : [];
  });
  const baselines = ordered.filter((baseline) =>
    ordered.some(
      (candidate) =>
        candidate.id !== baseline.id &&
        getVersionId(candidate) === getVersionId(baseline),
    ),
  );
  const isExplicit =
    requestedBaseline !== undefined || requestedCandidate !== undefined;
  const baseline = isExplicit
    ? baselines.find((entry) => entry.id === requestedBaseline)
    : baselines[0];
  const candidates = ordered.filter(
    (entry) =>
      entry.id !== baseline?.id &&
      getVersionId(entry) === getVersionId(baseline),
  );
  const candidate = isExplicit
    ? candidates.find((entry) => entry.id === requestedCandidate)
    : candidates[0];
  const status = isLoading
    ? "loading"
    : baseline && candidate
      ? "ready"
      : "unavailable";

  return { baselines, baseline, candidates, candidate, status } as const;
};

const useTestSuitePair = (
  experimentIds: string[],
  experiments: Experiment[] | undefined,
  isLoading: boolean,
  resetSelection: () => void,
) => {
  const [params, setParams] = useQueryParams(PAIR_QUERY_PARAMS);
  const { baselines, baseline, candidates, candidate, status } = useMemo(
    () =>
      getPairOptions(
        experimentIds,
        experiments,
        params.baseline,
        params.candidate,
        isLoading,
      ),
    [experimentIds, experiments, params.baseline, params.candidate, isLoading],
  );
  const view: ItemsView =
    params.pairView === "all" || params.pairView === "new_failures"
      ? params.pairView
      : "experiments";
  const baselineId = baseline?.id;
  const candidateId = candidate?.id;
  const pair = useMemo<ExperimentPairRequest | undefined>(
    () =>
      status === "ready" && baselineId && candidateId && view !== "experiments"
        ? { baselineId, candidateId, view }
        : undefined,
    [baselineId, candidateId, status, view],
  );
  const state = useMemo(
    () =>
      view === "experiments"
        ? { experiments, experimentsIds: experimentIds }
        : {
            experiments:
              pair && baseline && candidate ? [baseline, candidate] : [],
            experimentsIds: pair ? [pair.baselineId, pair.candidateId] : [],
          },
    [baseline, candidate, experimentIds, experiments, pair, view],
  );

  const update = (
    nextView: ItemsView,
    nextBaseline?: string,
    nextCandidate?: string,
  ) => {
    resetSelection();
    setParams(
      {
        pairView: nextView === "experiments" ? undefined : nextView,
        baseline: nextView === "experiments" ? undefined : nextBaseline,
        candidate: nextView === "experiments" ? undefined : nextCandidate,
        page: 1,
        row: undefined,
        trace: undefined,
        span: undefined,
        expandedCommentSections: undefined,
      },
      "pushIn",
    );
  };

  return {
    ...state,
    pair,
    view,
    status,
    baselines,
    candidates,
    baseline,
    candidate,
    setView: (nextView: ItemsView) => update(nextView, baselineId, candidateId),
    setBaseline: (id: string) => {
      const next = getPairOptions(
        experimentIds,
        experiments,
        id,
        id === candidateId ? baselineId : candidateId,
      );
      update(
        view === "experiments" ? "all" : view,
        id,
        next.candidate?.id ?? next.candidates[0]?.id,
      );
    },
    setCandidate: (id: string) =>
      update(view === "experiments" ? "all" : view, baselineId, id),
  };
};

export default useTestSuitePair;
