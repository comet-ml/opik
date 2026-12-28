import React, { useCallback, useEffect, useMemo } from "react";
import { isAxiosError } from "axios";
import isUndefined from "lodash/isUndefined";
import get from "lodash/get";
import sortBy from "lodash/sortBy";
import {
  ColumnDef,
  ColumnPinningState,
  createColumnHelper,
} from "@tanstack/react-table";

import {
  CELL_VERTICAL_ALIGNMENT,
  COLUMN_COMMENTS_ID,
  COLUMN_DURATION_ID,
  COLUMN_FEEDBACK_SCORES_ID,
  COLUMN_ID_ID,
  COLUMN_SELECT_ID,
  COLUMN_TYPE,
  COLUMN_USAGE_ID,
  ColumnData,
  DynamicColumn,
  OnChangeFn,
  ROW_HEIGHT,
} from "@/types/shared";
import DataTable from "@/shared/DataTable/DataTable";
import DataTableVirtualBody from "@/shared/DataTable/DataTableVirtualBody";
import DataTablePagination from "@/shared/DataTablePagination/DataTablePagination";
import DataTableNoData from "@/shared/DataTableNoData/DataTableNoData";
import DataTableRowHeightSelector from "@/shared/DataTableRowHeightSelector/DataTableRowHeightSelector";
import SearchInput from "@/shared/SearchInput/SearchInput";
import IdCell from "@/shared/DataTableCells/IdCell";
import AutodetectCell from "@/shared/DataTableCells/AutodetectCell";
import CompareExperimentsOutputCell from "@/v2/pages-shared/experiments/CompareExperimentsOutputCell/CompareExperimentsOutputCell";
import { resolveCompareExperimentsFeedbackScoreCell } from "@/v2/pages-shared/experiments/CompareExperimentsFeedbackScoreCell/CompareExperimentsFeedbackScoreCell";
import TraceDetailsPanel from "@/v2/pages-shared/traces/TraceDetailsPanel/TraceDetailsPanel";
import CompareExperimentsPanel from "@/v2/pages/CompareExperimentsPage/CompareExperimentsPanel/CompareExperimentsPanel";
import CompareExperimentsActionsPanel from "@/v2/pages/CompareExperimentsPage/CompareExperimentsActionsPanel";
import CompareExperimentsNameCell from "@/v2/pages-shared/experiments/CompareExperimentsNameCell/CompareExperimentsNameCell";
import ColumnsButton from "@/shared/ColumnsButton/ColumnsButton";
import FiltersButton from "@/shared/FiltersButton/FiltersButton";
import useAppStore from "@/store/AppStore";
import { Experiment, ExperimentsCompare } from "@/types/datasets";
import { useDatasetIdFromCompareExperimentsURL } from "@/v2/pages/CompareExperimentsPage/useDatasetIdFromCompareExperimentsURL";
import { useTruncationEnabled } from "@/contexts/server-sync-provider";
import {
  convertColumnDataToColumn,
  hasAnyVisibleColumns,
  isColumnSortable,
  mapColumnDataFields,
} from "@/lib/table";
import { Separator } from "@/ui/separator";
import { Button } from "@/ui/button";
import Loader from "@/shared/Loader/Loader";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/ui/select";
import FeedbackScoreHeader from "@/shared/DataTableHeaders/FeedbackScoreHeader";
import { formatScoreDisplay } from "@/lib/feedback-scores";
import ExperimentsFeedbackScoresSelect from "@/v2/pages-shared/experiments/ExperimentsFeedbackScoresSelect/ExperimentsFeedbackScoresSelect";
import {
  calculateHeightStyle,
  generateSelectColumDef,
  PAGE_BODY_SELECT_COLUMN_SIZE,
} from "@/shared/DataTable/utils";
import { calculateLineHeight } from "@/lib/experiments";
import { formatDuration } from "@/lib/date";
import { formatCost } from "@/lib/money";
import SectionHeader from "@/shared/DataTableHeaders/SectionHeader";
import CommentsCell from "@/shared/DataTableCells/CommentsCell";
import PageBodyStickyContainer from "@/shared/PageBodyStickyContainer/PageBodyStickyContainer";
import PageBodyStickyTableWrapper from "@/v2/layout/PageBodyStickyTableWrapper/PageBodyStickyTableWrapper";
import DurationCell from "@/shared/DataTableCells/DurationCell";
import CostCell from "@/shared/DataTableCells/CostCell";
import useExperimentItemsState from "@/v2/pages-shared/experiments/useExperimentItemsState";
import useExperimentItemsData from "@/v2/pages-shared/experiments/useExperimentItemsData";
import getAllCompareExperimentsItems from "@/api/datasets/getAllCompareExperimentsItems";
import useExperimentItemsSidebar from "@/v2/pages-shared/experiments/useExperimentItemsSidebar";
import PassedCell from "@/v2/pages-shared/experiments/TestSuiteExperiment/PassedCell";
import TestSuiteExperimentPanel from "@/v2/pages-shared/experiments/TestSuiteExperiment/ExperimentItemSidebar/TestSuiteExperimentPanel";
import useTestSuitePair from "./useTestSuitePair";

const getRowId = (d: ExperimentsCompare) => d.id;

const calculateVerticalAlignment = (count: number) =>
  count === 1 ? undefined : CELL_VERTICAL_ALIGNMENT.start;

const columnHelper = createColumnHelper<ExperimentsCompare>();

const COLUMN_EXPERIMENT_NAME_ID = "experiment_name";
const COLUMN_PASSED_ID = "passed";
const STORAGE_PREFIX = "compare-experiments";
const DYNAMIC_COLUMNS_KEY = "compare-experiments-dynamic-columns";
const EVAL_SUITE_ECHOED_OUTPUT_KEY = "input";

function getFilterColumns(): ColumnData<ExperimentsCompare>[] {
  return [
    {
      id: COLUMN_ID_ID,
      label: "Item ID",
      type: COLUMN_TYPE.string,
    },
    {
      id: COLUMN_DURATION_ID,
      label: "Duration",
      type: COLUMN_TYPE.duration,
    },
    {
      id: COLUMN_COMMENTS_ID,
      label: "Comments",
      type: COLUMN_TYPE.string,
    },
    {
      id: "output",
      label: "Evaluation task",
      type: COLUMN_TYPE.string,
    },
    {
      id: COLUMN_FEEDBACK_SCORES_ID,
      label: "Feedback scores",
      type: COLUMN_TYPE.numberDictionary,
    },
  ];
}

const DEFAULT_COLUMN_PINNING: ColumnPinningState = {
  left: [COLUMN_SELECT_ID],
  right: [],
};

export const DEFAULT_SELECTED_COLUMNS: string[] = [
  COLUMN_DURATION_ID,
  `${COLUMN_USAGE_ID}.total_tokens`,
  "total_estimated_cost",
];

export type ExperimentItemsTabProps = {
  experimentsIds: string[];
  experiments?: Experiment[];
  isLoadingExperiments?: boolean;
  isTestSuite?: boolean;
  datasetId?: string;
};

const ExperimentItemsTab: React.FunctionComponent<ExperimentItemsTabProps> = ({
  experimentsIds: allExperimentIds,
  experiments: allExperiments,
  isLoadingExperiments = false,
  isTestSuite: originalIsTestSuite,
  datasetId: datasetIdProp,
}) => {
  const datasetIdFromURL = useDatasetIdFromCompareExperimentsURL();
  const datasetId = datasetIdProp ?? datasetIdFromURL;
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const truncationEnabled = useTruncationEnabled();

  const {
    page,
    setPage,
    size,
    setSize,
    height,
    setHeight,
    search,
    setSearch,
    filters,
    setFilters,
    columnsWidth,
    setColumnsWidth,
    selectedColumns,
    setSelectedColumns,
    columnsOrder,
    setColumnsOrder,
    scoresColumnsOrder,
    setScoresColumnsOrder,
    outputColumnsOrder,
    setOutputColumnsOrder,
    sorting,
    setSorting,
    rowSelection,
    setRowSelection,
  } = useExperimentItemsState({
    storagePrefix: STORAGE_PREFIX,
    defaultSelectedColumns: DEFAULT_SELECTED_COLUMNS,
  });

  const pairState = useTestSuitePair(
    allExperimentIds,
    allExperiments,
    isLoadingExperiments || allExperiments === undefined,
    () => setRowSelection({}),
  );
  const { experiments, experimentsIds, pair } = pairState;
  const isPairUnresolved = pairState.view !== "experiments" && !pair;
  const isTestSuite = originalIsTestSuite || Boolean(pair);

  useEffect(() => {
    setRowSelection({});
  }, [pair, setRowSelection]);

  const {
    rows,
    total,
    counts,
    error,
    sortableColumns,
    columnsStatistic,
    dynamicDatasetColumns,
    dynamicOutputColumns,
    dynamicScoresColumns,
    isPending,
    isFetching,
    isPlaceholderData,
    refetchExportData,
  } = useExperimentItemsData({
    workspaceName,
    datasetId,
    experimentsIds,
    pair,
    enabled: !isPairUnresolved,
    filters,
    sorting,
    search: search as string,
    page: page as number,
    size: size as number,
    truncate: truncationEnabled,
    setSelectedColumns,
    dynamicColumnsKey: DYNAMIC_COLUMNS_KEY,
  });

  const {
    activeRowId,
    activeRow,
    traceId,
    setTraceId,
    spanId,
    setSpanId,
    handleRowClick,
    handleRowChange,
    handleClose,
    hasNext,
    hasPrevious,
    setExpandedCommentSections,
  } = useExperimentItemsSidebar(rows);

  const experimentsCount = experimentsIds.length;
  const noDataText =
    pair && error
      ? isAxiosError(error) && error.response?.status === 422
        ? "Both experiments must be completed and use the same test suite version."
        : "Could not load the experiment pair."
      : pair?.view === "new_failures"
        ? "No new failures match the current filters."
        : "There is no data for the selected experiments";

  const columnPinning = useMemo<ColumnPinningState>(
    () => ({
      left: [COLUMN_SELECT_ID, COLUMN_EXPERIMENT_NAME_ID],
      right: isTestSuite ? [COLUMN_PASSED_ID] : [],
    }),
    [isTestSuite],
  );

  const filtersConfig = useMemo(
    () => ({
      rowsMap: {
        [COLUMN_FEEDBACK_SCORES_ID]: {
          keyComponent: ExperimentsFeedbackScoresSelect,
          keyComponentProps: {
            experimentsIds,
            placeholder: "Select score",
          },
        },
      },
    }),
    [experimentsIds],
  );

  const datasetColumnsData = useMemo(() => {
    return [
      {
        id: COLUMN_ID_ID,
        label: "Item ID",
        type: COLUMN_TYPE.string,
        cell: IdCell as never,
        verticalAlignment: calculateVerticalAlignment(experimentsCount),
        size: 180,
        sortable: isColumnSortable(COLUMN_ID_ID, sortableColumns),
      } as ColumnData<ExperimentsCompare>,
      ...dynamicDatasetColumns.map(
        ({ label, id, columnType }) =>
          ({
            id,
            label,
            type: columnType,
            accessorFn: (row) => get(row, ["data", label], ""),
            cell: AutodetectCell as never,
            verticalAlignment: calculateVerticalAlignment(experimentsCount),
            overrideRowHeight:
              experimentsCount === 1 ? undefined : ROW_HEIGHT.large,
            ...(columnType === COLUMN_TYPE.dictionary && { size: 400 }),
          }) as ColumnData<ExperimentsCompare>,
      ),
    ];
  }, [dynamicDatasetColumns, experimentsCount, sortableColumns]);

  const visibleOutputColumns = useMemo(
    () =>
      isTestSuite
        ? dynamicOutputColumns.filter(
            (c: DynamicColumn) => c.label !== EVAL_SUITE_ECHOED_OUTPUT_KEY,
          )
        : dynamicOutputColumns,
    [dynamicOutputColumns, isTestSuite],
  );

  const outputColumnsData = useMemo(() => {
    return [
      ...visibleOutputColumns.map(
        ({ label, id, columnType }: DynamicColumn) =>
          ({
            id,
            label,
            type: columnType,
            cell: CompareExperimentsOutputCell as never,
            customMeta: {
              experiments,
              experimentsIds,
              outputKey: label,
              openTrace: setTraceId,
            },
            ...(columnType === COLUMN_TYPE.dictionary && { size: 400 }),
          }) as ColumnData<ExperimentsCompare>,
      ),
      {
        id: COLUMN_DURATION_ID,
        label: "Duration",
        type: COLUMN_TYPE.duration,
        cell: DurationCell.Compare as never,
        statisticKey: "duration",
        statisticDataFormater: formatDuration,
        statisticTooltipFormater: formatDuration,
        customMeta: {
          experimentsIds,
        },
      },
      {
        id: `${COLUMN_USAGE_ID}.total_tokens`,
        label: "Total tokens",
        type: COLUMN_TYPE.number,
        cell: CostCell.Compare as never,
        statisticKey: `${COLUMN_USAGE_ID}.total_tokens`,
        supportsPercentiles: true,
        customMeta: {
          experimentsIds,
          accessor: `${COLUMN_USAGE_ID}.total_tokens`,
          formatter: (value: number) => value.toLocaleString(),
        },
      },
      {
        id: "total_estimated_cost",
        label: "Estimated cost",
        type: COLUMN_TYPE.cost,
        cell: CostCell.Compare as never,
        statisticKey: "total_estimated_cost",
        statisticDataFormater: formatCost,
        statisticTooltipFormater: (value: number) =>
          formatCost(value, { modifier: "full" }),
        supportsPercentiles: true,
        customMeta: {
          experimentsIds,
          accessor: "total_estimated_cost",
        },
      },
      {
        id: COLUMN_COMMENTS_ID,
        label: "Comments",
        type: COLUMN_TYPE.string,
        cell: CommentsCell.Compare as never,
        sortable: isColumnSortable(COLUMN_COMMENTS_ID, sortableColumns),
        customMeta: {
          experimentsIds,
        },
      } as ColumnData<ExperimentsCompare>,
    ];
  }, [
    visibleOutputColumns,
    experiments,
    experimentsIds,
    setTraceId,
    sortableColumns,
  ]);

  const scoresColumnsData = useMemo(() => {
    return dynamicScoresColumns.map(
      ({ label, id, columnType }) =>
        ({
          id,
          label,
          type: columnType,
          header: FeedbackScoreHeader as never,
          cell: resolveCompareExperimentsFeedbackScoreCell(label) as never,
          statisticKey: `${COLUMN_FEEDBACK_SCORES_ID}.${label}`,
          statisticDataFormater: formatScoreDisplay,
          supportsPercentiles: true,
          customMeta: {
            experimentsIds,
            scoreName: label,
          },
        }) as ColumnData<ExperimentsCompare>,
    );
  }, [dynamicScoresColumns, experimentsIds]);

  const selectedRows: Array<ExperimentsCompare> = useMemo(() => {
    return rows.filter((row) => rowSelection[row.id]);
  }, [rowSelection, rows]);

  // With rows selected, export just those - they are already on screen, so one refetch of this page is enough.
  // With nothing selected, export the whole result set behind the current filters, which needs every page.
  const getDataForExport = useCallback(async (): Promise<
    ExperimentsCompare[]
  > => {
    if (!selectedRows.length) {
      return getAllCompareExperimentsItems({
        workspaceName,
        datasetId,
        experimentsIds,
        pair,
        filters,
        sorting,
        search: search as string,
      });
    }

    const result = await refetchExportData();

    if (result.error) {
      throw result.error;
    }

    if (!result.data?.content) {
      throw new Error("Failed to fetch data");
    }

    const allRows = result.data.content;
    const selectedIds = Object.keys(rowSelection);

    return allRows.filter((row) => selectedIds.includes(row.id));
  }, [
    selectedRows.length,
    workspaceName,
    datasetId,
    experimentsIds,
    pair,
    filters,
    sorting,
    search,
    refetchExportData,
    rowSelection,
  ]);

  const columns = useMemo(() => {
    const retVal = [
      generateSelectColumDef<ExperimentsCompare>(
        { verticalAlignment: calculateVerticalAlignment(experimentsCount) },
        PAGE_BODY_SELECT_COLUMN_SIZE,
      ),
    ];

    if (hasAnyVisibleColumns(datasetColumnsData, selectedColumns)) {
      retVal.push(
        columnHelper.group({
          id: "dataset",
          meta: {
            header: isTestSuite ? "Test suite" : "Dataset",
          },
          header: SectionHeader,
          columns: convertColumnDataToColumn<
            ExperimentsCompare,
            ExperimentsCompare
          >(datasetColumnsData, {
            selectedColumns,
            columnsOrder,
            sortableColumns,
          }),
        }),
      );
    }

    if (experimentsCount > 1) {
      retVal.push(
        columnHelper.group({
          id: "experiments",
          meta: {
            header: "Experiments",
          },
          header: SectionHeader,
          columns: convertColumnDataToColumn<
            ExperimentsCompare,
            ExperimentsCompare
          >(
            [
              {
                id: COLUMN_EXPERIMENT_NAME_ID,
                label: "Name",
                cell: CompareExperimentsNameCell as never,
                customMeta: {
                  experiments,
                  experimentsIds,
                },
              },
            ],
            {},
          ),
        }),
      );
    }

    if (hasAnyVisibleColumns(outputColumnsData, selectedColumns)) {
      retVal.push(
        columnHelper.group({
          id: "evaluation",
          meta: {
            header: "Evaluation task (last trial)",
          },
          header: SectionHeader,
          columns: convertColumnDataToColumn<
            ExperimentsCompare,
            ExperimentsCompare
          >(outputColumnsData, {
            selectedColumns,
            columnsOrder: outputColumnsOrder,
            sortableColumns,
          }),
        }),
      );
    }

    if (hasAnyVisibleColumns(scoresColumnsData, selectedColumns)) {
      retVal.push(
        columnHelper.group({
          id: "scores",
          meta: {
            header: "Feedback scores",
          },
          header: SectionHeader,
          columns: convertColumnDataToColumn<
            ExperimentsCompare,
            ExperimentsCompare
          >(scoresColumnsData, {
            selectedColumns,
            columnsOrder: scoresColumnsOrder,
            sortableColumns,
          }),
        }),
      );
    }

    if (isTestSuite) {
      retVal.push(
        mapColumnDataFields<ExperimentsCompare, ExperimentsCompare>({
          id: COLUMN_PASSED_ID,
          label: "Result",
          iconType: "result" as const,
          type: COLUMN_TYPE.string,
          cell: PassedCell as never,
          size: 140,
          minSize: 140,
          customMeta: {
            experimentsIds,
            experiments,
          },
        }),
      );
    }

    return retVal;
  }, [
    experimentsCount,
    isTestSuite,
    datasetColumnsData,
    selectedColumns,
    outputColumnsData,
    scoresColumnsData,
    columnsOrder,
    experiments,
    experimentsIds,
    outputColumnsOrder,
    scoresColumnsOrder,
    sortableColumns,
  ]);

  const columnsToExport = useMemo(() => {
    return columns
      .reduce<Array<ColumnDef<ExperimentsCompare>>>((acc, c) => {
        const subColumns = get(c, "columns");
        return acc.concat(subColumns ? subColumns : [c]);
      }, [])
      .map((c) => get(c, "accessorKey", ""))
      .filter((c) =>
        c === COLUMN_SELECT_ID
          ? false
          : selectedColumns.includes(c) ||
            (DEFAULT_COLUMN_PINNING.left || []).includes(c) ||
            (columnPinning.right || []).includes(c),
      );
  }, [columns, selectedColumns, columnPinning]);

  const filterColumns = useMemo(() => {
    return [
      ...sortBy(dynamicDatasetColumns, "label").map(
        ({ id, label, columnType }) => ({
          id,
          label: `${label} (${isTestSuite ? "Test suite" : "Dataset"})`,
          type: columnType,
        }),
      ),
      ...sortBy(visibleOutputColumns, "label").map(({ id, label }) => ({
        id,
        label: `${label} (Output)`,
        type: COLUMN_TYPE.string,
      })),
      ...getFilterColumns(),
    ];
  }, [dynamicDatasetColumns, visibleOutputColumns, isTestSuite]);

  const resizeConfig = useMemo(
    () => ({
      enabled: true,
      columnSizing: columnsWidth,
      onColumnResize: setColumnsWidth,
    }),
    [columnsWidth, setColumnsWidth],
  );

  const getRowHeightStyle = useCallback(
    (height: ROW_HEIGHT) =>
      experimentsCount > 1
        ? calculateLineHeight(height, experimentsCount)
        : calculateHeightStyle(height),
    [experimentsCount],
  );

  const columnSections = useMemo(() => {
    return [
      {
        title: "Evaluation task",
        columns: outputColumnsData,
        order: outputColumnsOrder,
        onOrderChange: setOutputColumnsOrder,
      },
      {
        title: "Feedback scores",
        columns: scoresColumnsData,
        order: scoresColumnsOrder,
        onOrderChange: setScoresColumnsOrder,
      },
    ];
  }, [
    outputColumnsData,
    outputColumnsOrder,
    setOutputColumnsOrder,
    scoresColumnsData,
    scoresColumnsOrder,
    setScoresColumnsOrder,
  ]);

  const meta = useMemo(
    () => ({
      onCommentsReply: (row: ExperimentsCompare, idx?: number) => {
        handleRowClick(row);

        if (isUndefined(idx)) return;

        setExpandedCommentSections([String(idx)]);
      },
      columnsStatistic,
      subRowHighlightColor: "var(--tag-lavender-bg)",
    }),
    [handleRowClick, setExpandedCommentSections, columnsStatistic],
  );

  const sharedPanelProps = useMemo(
    () => ({
      experimentsCompareId: activeRowId,
      experimentsCompare: activeRow,
      experimentsIds,
      experiments,
      hasPreviousRow: hasPrevious,
      hasNextRow: hasNext,
      openTrace: setTraceId as OnChangeFn<string>,
      onClose: handleClose,
      onRowChange: handleRowChange,
      isTraceDetailsOpened: Boolean(traceId),
    }),
    [
      activeRowId,
      activeRow,
      experimentsIds,
      experiments,
      hasPrevious,
      hasNext,
      setTraceId,
      handleClose,
      handleRowChange,
      traceId,
    ],
  );

  const isTableLoading = isPending || (isPlaceholderData && rows.length === 0);

  if (isPairUnresolved) {
    if (pairState.status === "loading") return <Loader />;
    return (
      <div className="flex items-center gap-2 py-4">
        <p role="status" className="comet-body-s text-muted-foreground">
          This pair is unavailable. Select two completed experiments on the same
          test suite version.
        </p>
        <Button
          variant="outline"
          size="sm"
          onClick={() => pairState.setView("experiments")}
        >
          All experiments
        </Button>
      </div>
    );
  }

  return (
    <>
      <PageBodyStickyContainer
        className="-mt-4 flex flex-wrap items-center justify-between gap-x-8 gap-y-2 py-4"
        direction="bidirectional"
        limitWidth
      >
        {pairState.baseline && pairState.candidate && (
          <div className="flex w-full flex-wrap items-center gap-2">
            <Select
              value={pairState.baseline.id}
              onValueChange={pairState.setBaseline}
            >
              <SelectTrigger
                aria-label="Baseline experiment"
                className="h-8 w-44"
              >
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {pairState.baselines.map((experiment) => (
                  <SelectItem key={experiment.id} value={experiment.id}>
                    <span>Baseline · {experiment.name || experiment.id}</span>
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
            <Select
              value={pairState.candidate.id}
              onValueChange={pairState.setCandidate}
            >
              <SelectTrigger
                aria-label="Candidate experiment"
                className="h-8 w-44"
              >
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {pairState.candidates.map((experiment) => (
                  <SelectItem key={experiment.id} value={experiment.id}>
                    <span>Candidate · {experiment.name || experiment.id}</span>
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
            <Select
              value={pairState.view}
              onValueChange={(view) => {
                if (
                  view === "all" ||
                  view === "new_failures" ||
                  view === "experiments"
                ) {
                  pairState.setView(view);
                }
              }}
            >
              <SelectTrigger aria-label="Items view" className="h-8 w-44">
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                <SelectItem value="experiments">All experiments</SelectItem>
                <SelectItem value="all">All pair items</SelectItem>
                <SelectItem value="new_failures">New failures</SelectItem>
              </SelectContent>
            </Select>
            {counts && pair && (
              <span
                className="comet-body-s text-muted-foreground"
                role="status"
              >
                {counts.new_failures.toLocaleString()} new failures ·{" "}
                {counts.comparable.toLocaleString()} comparable ·{" "}
                {counts.excluded.toLocaleString()} excluded
              </span>
            )}
          </div>
        )}
        <div className="flex items-center gap-2">
          <SearchInput
            searchText={search!}
            setSearchText={setSearch}
            placeholder={
              isTestSuite ? "Search test suite items" : "Search dataset items"
            }
            className="w-[200px] shrink-0"
            dimension="xs"
          />
          <FiltersButton
            columns={filterColumns}
            config={filtersConfig as never}
            filters={filters}
            onChange={setFilters}
            layout="icon"
            size="icon-2xs"
          />
        </div>
        <div className="flex items-center gap-2">
          <CompareExperimentsActionsPanel
            getDataForExport={getDataForExport}
            selectedRows={selectedRows}
            columnsToExport={columnsToExport}
            experiments={experiments}
            usePairVerdicts={Boolean(pair)}
            totalRows={total}
          />
          <Separator orientation="vertical" className="mx-[2px] h-4" />
          <DataTableRowHeightSelector
            type={height as ROW_HEIGHT}
            setType={setHeight}
            size="icon-2xs"
          />
          <ColumnsButton
            columns={datasetColumnsData}
            selectedColumns={selectedColumns}
            onSelectionChange={setSelectedColumns}
            order={columnsOrder}
            onOrderChange={setColumnsOrder}
            sections={columnSections}
            layout="labeled"
            size="2xs"
          ></ColumnsButton>
        </div>
      </PageBodyStickyContainer>
      <DataTable
        columns={columns}
        data={rows}
        onRowClick={handleRowClick}
        activeRowId={activeRowId ?? ""}
        resizeConfig={resizeConfig}
        selectionConfig={{
          rowSelection,
          setRowSelection,
        }}
        sortConfig={{
          enabled: true,
          sorting,
          setSorting,
        }}
        getRowId={getRowId}
        rowHeight={height as ROW_HEIGHT}
        getRowHeightStyle={getRowHeightStyle}
        columnPinning={columnPinning}
        noData={<DataTableNoData title={noDataText} />}
        TableWrapper={PageBodyStickyTableWrapper}
        TableBody={DataTableVirtualBody}
        columnVirtualization={{ enabled: true }}
        stickyHeader
        meta={meta}
        showSkeleton={isTableLoading}
        showLoadingOverlay={!isTableLoading && isPlaceholderData && isFetching}
      />
      <PageBodyStickyContainer
        className="py-4"
        direction="horizontal"
        limitWidth
      >
        <DataTablePagination
          page={page as number}
          pageChange={setPage}
          size={size as number}
          sizeChange={setSize}
          total={total}
          isLoadingTotal={Boolean(pair && isFetching)}
          supportsTruncation
          truncationEnabled={truncationEnabled}
        />
      </PageBodyStickyContainer>
      <TestSuiteExperimentPanel
        {...sharedPanelProps}
        pair={pair}
        experimentsCompareId={
          isTestSuite ? sharedPanelProps.experimentsCompareId : undefined
        }
        datasetId={datasetId ?? ""}
      />
      <CompareExperimentsPanel
        {...sharedPanelProps}
        experimentsCompareId={
          !isTestSuite ? sharedPanelProps.experimentsCompareId : undefined
        }
      />
      <TraceDetailsPanel
        traceId={traceId!}
        spanId={spanId!}
        setSpanId={setSpanId}
        open={Boolean(traceId)}
        onClose={() => {
          setTraceId("");
          setSpanId("");
        }}
      />
    </>
  );
};

export default ExperimentItemsTab;
