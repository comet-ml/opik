import React, { useCallback } from "react";
import get from "lodash/get";
import slugify from "slugify";
import uniq from "lodash/uniq";
import first from "lodash/first";
import countBy from "lodash/countBy";

import EvaluateExperimentTracesButton from "@/v2/pages/CompareExperimentsPage/EvaluateExperimentTracesButton/EvaluateExperimentTracesButton";
import ExportToButton from "@/shared/ExportToButton/ExportToButton";
import { EXPORT_ROW_LIMIT } from "@/api/datasets/getAllCompareExperimentsItems";
import { buildDocsUrl } from "@/lib/utils";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import {
  Experiment,
  ExperimentItem,
  ExperimentsCompare,
} from "@/types/datasets";
import {
  COLUMN_COMMENTS_ID,
  COLUMN_CREATED_AT_ID,
  COLUMN_ID_ID,
  COLUMN_FEEDBACK_SCORES_ID,
  COLUMN_DURATION_ID,
  COLUMN_USAGE_ID,
} from "@/types/shared";
import {
  EXPERIMENT_ITEM_OUTPUT_PREFIX,
  EXPERIMENT_ITEM_DATASET_PREFIX,
} from "@/constants/experiments";

const COLUMN_PASSED_ID = "passed";
const COLUMN_TOTAL_ESTIMATED_COST_ID = "total_estimated_cost";

const EXPERIMENT_ITEM_COLUMNS = [
  EXPERIMENT_ITEM_OUTPUT_PREFIX,
  COLUMN_COMMENTS_ID,
  COLUMN_DURATION_ID,
  COLUMN_USAGE_ID,
  COLUMN_TOTAL_ESTIMATED_COST_ID,
];
const FLAT_COLUMNS = [COLUMN_CREATED_AT_ID, COLUMN_ID_ID];

const processNestedExportColumn = (
  item: ExperimentItem,
  column: string,
  accumulator: Record<string, unknown>,
  rowData: object,
  prefix: string = "",
) => {
  const keys = column.split(".");
  const prefixColumnKey = first(keys) as string;

  if (prefixColumnKey === COLUMN_FEEDBACK_SCORES_ID) {
    const scoreName = keys.slice(1).join(".");
    const scoreObject = item.feedback_scores?.find((f) => f.name === scoreName);
    accumulator[`${prefix}${column}`] = get(scoreObject, "value", "-");

    if (scoreObject?.reason) {
      accumulator[`${prefix}${column}_reason`] = scoreObject.reason;
    }

    return;
  }

  if (prefixColumnKey === COLUMN_PASSED_ID) {
    accumulator[`${prefix}status`] = item?.status ?? "-";

    (item?.assertion_results ?? []).forEach((ar, index) => {
      const idx = index + 1;
      accumulator[`${prefix}assertion_${idx}.name`] = ar.value;
      accumulator[`${prefix}assertion_${idx}.result`] = ar.passed
        ? "passed"
        : "failed";
      if (ar.reason) {
        accumulator[`${prefix}assertion_${idx}.reason`] = ar.reason;
      }
    });

    return;
  }

  if (EXPERIMENT_ITEM_COLUMNS.includes(prefixColumnKey)) {
    accumulator[`${prefix}${column}`] = get(item ?? {}, keys, "-");

    return;
  }

  // Handle dataset columns with "data." prefix
  if (prefixColumnKey === EXPERIMENT_ITEM_DATASET_PREFIX) {
    const fieldName = keys.slice(1).join(".");
    accumulator[`${prefix}dataset.${fieldName}`] = get(rowData, fieldName, "-");

    return;
  }
};

export const mapExperimentExportRows = (
  rows: ExperimentsCompare[],
  columnsToExport: string[],
  experiments: Experiment[],
  usePairVerdicts: boolean,
): Record<string, unknown>[] => {
  const isAllNamesUnique =
    uniq(experiments.map((e) => e.name)).length === experiments.length;
  const nameMap = experiments.reduce<Record<string, string>>(
    (accumulator, e) => {
      accumulator[e.id] = isAllNamesUnique ? e.name : `${e.name}(${e.id})`;
      return accumulator;
    },
    {},
  );

  const isCompare = experiments?.length > 1;

  return rows.map((row) => {
    return columnsToExport.reduce<Record<string, unknown>>(
      (accumulator, column) => {
        if (FLAT_COLUMNS.includes(column)) {
          accumulator[column] = get(row, column, "");

          return accumulator;
        }

        const prefix = first(column.split(".")) as string;
        const isDatasetColumn = !(
          EXPERIMENT_ITEM_COLUMNS.includes(prefix) ||
          prefix === COLUMN_FEEDBACK_SCORES_ID ||
          prefix === COLUMN_PASSED_ID
        );

        if (isDatasetColumn) {
          // Handle dataset columns with "data." prefix
          const fieldName =
            prefix === EXPERIMENT_ITEM_DATASET_PREFIX
              ? column.replace(`${EXPERIMENT_ITEM_DATASET_PREFIX}.`, "")
              : column;
          accumulator[`dataset.${fieldName}`] = get(row.data, fieldName, "-");

          return accumulator;
        }

        if (usePairVerdicts) {
          experiments.forEach((experiment, index) => {
            const experimentPrefix = `${index === 0 ? "baseline" : "candidate"}.`;
            if (prefix === COLUMN_PASSED_ID) {
              accumulator[`${experimentPrefix}status`] =
                row.run_summaries_by_experiment?.[experiment.id]?.status ?? "-";
            }
            const trials = (row.experiment_items ?? [])
              .filter((item) => item.experiment_id === experiment.id)
              .sort(
                (left, right) =>
                  (left.trial_ordinal ?? Number.MAX_SAFE_INTEGER) -
                    (right.trial_ordinal ?? Number.MAX_SAFE_INTEGER) ||
                  left.id.localeCompare(right.id),
              );
            const ordinalCounts = countBy(trials, "trial_ordinal");
            let untrackedTrial = 0;
            trials.forEach((item) => {
              const ordinal = item.trial_ordinal;
              const trialKey =
                ordinal != null && ordinalCounts[ordinal] === 1
                  ? `trial_${ordinal + 1}`
                  : `untracked_trial_${++untrackedTrial}`;
              processNestedExportColumn(
                item,
                column,
                accumulator,
                row.data,
                `${experimentPrefix}${trialKey}.`,
              );
            });
          });
        } else if (isCompare) {
          (row.experiment_items ?? []).forEach((item) => {
            const prefix = `${nameMap[item.experiment_id] ?? "unknown"}.`;
            processNestedExportColumn(
              item,
              column,
              accumulator,
              row.data,
              prefix,
            );
          });
        } else {
          const item = row.experiment_items?.[0];
          processNestedExportColumn(item, column, accumulator, row.data);
        }

        return accumulator;
      },
      {},
    );
  });
};

type CompareExperimentsActionsPanelProps = {
  getDataForExport?: () => Promise<ExperimentsCompare[]>;
  selectedRows?: ExperimentsCompare[];
  columnsToExport?: string[];
  experiments?: Experiment[];
  totalRows?: number;
  usePairVerdicts?: boolean;
};

const CompareExperimentsActionsPanel: React.FC<
  CompareExperimentsActionsPanelProps
> = ({
  getDataForExport,
  selectedRows = [],
  columnsToExport,
  experiments,
  totalRows = 0,
  usePairVerdicts = false,
}) => {
  const isExportEnabled = useIsFeatureEnabled(FeatureToggleKeys.EXPORT_ENABLED);

  // A selection is bounded by the page on screen. With nothing selected the export covers the whole result set,
  // which is read page by page in the browser - so it is capped, and past the cap the SDK is the way out.
  const hasSelection = Boolean(selectedRows.length);
  const exceedsExportLimit = !hasSelection && totalRows > EXPORT_ROW_LIMIT;

  const exportTooltip = !isExportEnabled ? (
    "Export functionality is disabled for this installation"
  ) : exceedsExportLimit ? (
    <span>
      {`This view contains ${totalRows.toLocaleString()} rows. The limit that can be exported is ${EXPORT_ROW_LIMIT.toLocaleString()}. Filter it down or `}
      <a
        href={buildDocsUrl("/evaluation/advanced/export_experiment_results")}
        target="_blank"
        rel="noreferrer"
        className="underline"
      >
        export with the SDK
      </a>
      .
    </span>
  ) : undefined;

  const singleExperiment =
    experiments?.length === 1 ? experiments[0] : undefined;

  const mapRowData = useCallback(async () => {
    if (!columnsToExport || !getDataForExport) return [];

    const rows = await getDataForExport();

    return mapExperimentExportRows(
      rows,
      columnsToExport,
      experiments ?? [],
      usePairVerdicts,
    );
  }, [getDataForExport, columnsToExport, experiments, usePairVerdicts]);

  const generateFileName = useCallback(
    (extension = "csv") => {
      const fileName =
        experiments?.length === 1
          ? experiments[0].name
          : `compare ${experiments?.length}`;
      return `${slugify(fileName, {
        lower: true,
      })}.${extension}`;
    },
    [experiments],
  );

  return (
    <div className="flex items-center gap-2">
      <EvaluateExperimentTracesButton experiment={singleExperiment} />
      {columnsToExport && (
        <ExportToButton
          buttonSize="icon-2xs"
          disabled={
            exceedsExportLimit ||
            columnsToExport.length === 0 ||
            !isExportEnabled
          }
          getData={mapRowData}
          generateFileName={generateFileName}
          tooltipContent={exportTooltip}
        />
      )}
    </div>
  );
};

export default CompareExperimentsActionsPanel;
