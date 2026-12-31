import React, { useCallback, useMemo, useRef, useState } from "react";
import {
  JsonParam,
  NumberParam,
  StringParam,
  useQueryParam,
} from "use-query-params";
import { useNavigate } from "@tanstack/react-router";
import useLocalStorageState from "use-local-storage-state";
import { keepPreviousData } from "@tanstack/react-query";
import {
  ColumnDef,
  ColumnPinningState,
  ColumnSort,
  RowSelectionState,
} from "@tanstack/react-table";
import round from "lodash/round";

import {
  COLUMN_ID_ID,
  COLUMN_NAME_ID,
  COLUMN_SELECT_ID,
  COLUMN_TYPE,
  ColumnData,
} from "@/types/shared";
import { EvaluatorsRule, UI_EVALUATORS_RULE_TYPE } from "@/types/automations";
import { convertColumnDataToColumn, migrateSelectedColumns } from "@/lib/table";
import {
  generateActionsColumDef,
  generateSelectColumDef,
} from "@/shared/DataTable/utils";
import useQueryParamAndLocalStorageState from "@/hooks/useQueryParamAndLocalStorageState";
import SearchInput from "@/shared/SearchInput/SearchInput";
import { Separator } from "@/ui/separator";
import ColumnsButton from "@/shared/ColumnsButton/ColumnsButton";
import FiltersButton from "@/shared/FiltersButton/FiltersButton";
import DataTable from "@/shared/DataTable/DataTable";
import DataTableNoData from "@/shared/DataTableNoData/DataTableNoData";
import DataTablePagination from "@/shared/DataTablePagination/DataTablePagination";
import IdCell from "@/shared/DataTableCells/IdCell";
import StatusCell from "@/shared/DataTableCells/StatusCell";
import TagCell from "@/shared/DataTableCells/TagCell";
import useRulesList from "@/api/automations/useRulesList";
import TimeCell from "@/shared/DataTableCells/TimeCell";
import PageEmptyState from "@/shared/PageEmptyState/PageEmptyState";
import { buildDocsUrl } from "@/v2/lib/utils";
import emptyOnlineEvalLightUrl from "/images/empty-online-eval-light.svg";
import emptyOnlineEvalDarkUrl from "/images/empty-online-eval-dark.svg";
import RuleEditorPanel from "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorPanel";
import CreateRuleMenu from "@/v2/pages-shared/automations/CreateRuleMenu";
import RulesActionsPanel from "@/v2/pages-shared/automations/RulesActionsPanel";
import RuleRowActionsCell from "@/v2/pages-shared/automations/RuleRowActionsCell";
import RuleLogsCell from "@/v2/pages-shared/automations/RuleLogsCell";
import RuleTracesCell from "@/v2/pages-shared/automations/RuleTracesCell";
import { EvaluationTracesSidebar } from "@/v2/pages-shared/automations/EvaluationTracesSidebar";
import { capitalizeFirstLetter } from "@/lib/utils";
import {
  getRuleUIType,
  getUIRuleScope,
} from "@/v2/pages-shared/automations/RuleEditorPanel/helpers";
import { usePermissions } from "@/contexts/PermissionsContext";

import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { useActiveProjectId, useActiveWorkspaceName } from "@/store/AppStore";

const getRowId = (d: EvaluatorsRule) => d.id;

const DEFAULT_COLUMNS: ColumnData<EvaluatorsRule>[] = [
  {
    id: COLUMN_NAME_ID,
    label: "Name",
    type: COLUMN_TYPE.string,
    sortable: true,
  },
  {
    id: COLUMN_ID_ID,
    label: "ID",
    type: COLUMN_TYPE.string,
    cell: IdCell as never,
  },
  {
    id: "last_updated_at",
    label: "Last updated",
    type: COLUMN_TYPE.time,
    cell: TimeCell as never,
  },
  {
    id: "created_by",
    label: "Created by",
    type: COLUMN_TYPE.string,
  },
  {
    id: "created_at",
    label: "Created",
    type: COLUMN_TYPE.time,
    cell: TimeCell as never,
  },
  {
    id: "sampling_rate",
    label: "Sampling rate",
    type: COLUMN_TYPE.number,
    accessorFn: (row) => `${round(row.sampling_rate * 100, 1)}%`,
  },
  {
    id: "type",
    label: "Scope",
    type: COLUMN_TYPE.category,
    cell: TagCell as never,
    accessorFn: (row) => capitalizeFirstLetter(getUIRuleScope(row.type)),
    customMeta: { colored: false },
  },
  {
    id: "enabled",
    label: "Status",
    type: COLUMN_TYPE.string,
    cell: StatusCell as never,
  },
];

const FILTER_COLUMNS = DEFAULT_COLUMNS.filter(
  (col) =>
    col.id !== "type" && col.id !== "enabled" && col.id !== "sampling_rate",
);

const DEFAULT_COLUMN_PINNING: ColumnPinningState = {
  left: [COLUMN_SELECT_ID],
  right: [],
};

const DEFAULT_SELECTED_COLUMNS: string[] = [
  COLUMN_NAME_ID,
  "enabled",
  "sampling_rate",
  "type",
  "last_updated_at",
];

const DEFAULT_COLUMNS_ORDER: string[] = [
  COLUMN_ID_ID,
  COLUMN_NAME_ID,
  "enabled",
  "sampling_rate",
  "type",
  "last_updated_at",
  "created_at",
  "created_by",
];

const SELECTED_COLUMNS_KEY = "workspace-rules-selected-columns";
const SELECTED_COLUMNS_KEY_V2 = `${SELECTED_COLUMNS_KEY}-v2`;
const COLUMNS_WIDTH_KEY = "workspace-rules-columns-width";
const COLUMNS_ORDER_KEY = "workspace-rules-columns-order";
const COLUMNS_SORT_KEY = "workspace-rules-columns-sort";
const PAGINATION_SIZE_KEY = "workspace-rules-pagination-size";

export const OnlineEvaluationPage: React.FC = () => {
  const navigate = useNavigate();
  const workspaceName = useActiveWorkspaceName();
  const projectId = useActiveProjectId()!;
  const isJudgeAlignmentEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.JUDGE_ALIGNMENT_ENABLED,
  );
  const {
    permissions: { canUpdateOnlineEvaluationRules },
  } = usePermissions();

  const resetDialogKeyRef = useRef(0);
  const [openDialogForCreate, setOpenDialogForCreate] =
    useState<boolean>(false);
  const [createRuleType, setCreateRuleType] = useState<UI_EVALUATORS_RULE_TYPE>(
    UI_EVALUATORS_RULE_TYPE.llm_judge,
  );
  const [search = "", setSearch] = useQueryParam("search", StringParam, {
    updateType: "replaceIn",
  });

  const [editRuleId, setEditRuleId] = useQueryParam("editRule", StringParam, {
    updateType: "replaceIn",
  });

  const [cloneRuleId, setCloneRuleId] = useQueryParam(
    "cloneRule",
    StringParam,
    {
      updateType: "replaceIn",
    },
  );

  const [filters = [], setFilters] = useQueryParam("filters", JsonParam, {
    updateType: "replaceIn",
  });

  const [sortedColumns, setSortedColumns] = useQueryParamAndLocalStorageState<
    ColumnSort[]
  >({
    localStorageKey: COLUMNS_SORT_KEY,
    queryKey: "sorting",
    defaultValue: [],
    queryParamConfig: JsonParam,
  });

  const [page = 1, setPage] = useQueryParam("page", NumberParam, {
    updateType: "replaceIn",
  });

  const [size, setSize] = useQueryParamAndLocalStorageState<
    number | null | undefined
  >({
    localStorageKey: PAGINATION_SIZE_KEY,
    queryKey: "size",
    defaultValue: 10,
    queryParamConfig: NumberParam,
    syncQueryWithLocalStorageOnInit: true,
  });

  const [rowSelection, setRowSelection] = useState<RowSelectionState>({});

  const { data, isPending, isPlaceholderData, isFetching } = useRulesList(
    {
      projectId,
      page: page as number,
      size: size as number,
      search: search as string,
      filters,
      sorting: sortedColumns,
    },
    {
      placeholderData: keepPreviousData,
    },
  );

  const sortableBy: string[] = useMemo(
    () => data?.sortable_by ?? [],
    [data?.sortable_by],
  );
  const noData = !search && filters.length === 0;
  const noDataText = noData ? `There are no rules yet` : "No search results";

  const rows: EvaluatorsRule[] = useMemo(() => data?.content ?? [], [data]);

  const editingRule = rows.find((r) => r.id === editRuleId);
  const cloningRule = rows.find((r) => r.id === cloneRuleId);

  const isDialogOpen =
    canUpdateOnlineEvaluationRules &&
    (Boolean(editingRule) || Boolean(cloningRule) || openDialogForCreate);

  const dialogRule = editingRule || cloningRule;
  const dialogRuleType = dialogRule
    ? getRuleUIType(dialogRule)
    : createRuleType;

  const [selectedColumns, setSelectedColumns] = useLocalStorageState<string[]>(
    SELECTED_COLUMNS_KEY_V2,
    {
      defaultValue: migrateSelectedColumns(
        SELECTED_COLUMNS_KEY,
        DEFAULT_SELECTED_COLUMNS,
        [COLUMN_NAME_ID],
      ),
    },
  );

  const [columnsOrder, setColumnsOrder] = useLocalStorageState<string[]>(
    COLUMNS_ORDER_KEY,
    {
      defaultValue: DEFAULT_COLUMNS_ORDER,
    },
  );

  const [columnsWidth, setColumnsWidth] = useLocalStorageState<
    Record<string, number>
  >(COLUMNS_WIDTH_KEY, {
    defaultValue: {},
  });

  const selectedRows: EvaluatorsRule[] = useMemo(() => {
    return rows.filter((row) => rowSelection[row.id]);
  }, [rowSelection, rows]);

  const handleOpenEditDialog = useCallback(
    (ruleId: string) => {
      setEditRuleId(ruleId);
      resetDialogKeyRef.current = resetDialogKeyRef.current + 1;
    },
    [setEditRuleId],
  );

  const handleRowClick = useCallback(
    (rule: EvaluatorsRule) => {
      if (!isJudgeAlignmentEnabled) {
        handleOpenEditDialog(rule.id);
        return;
      }
      navigate({
        to: "/$workspaceName/projects/$projectId/online-evaluation/$ruleId",
        params: { workspaceName, projectId, ruleId: rule.id },
      });
    },
    [
      isJudgeAlignmentEnabled,
      handleOpenEditDialog,
      navigate,
      workspaceName,
      projectId,
    ],
  );

  const handleOpenCloneDialog = useCallback(
    (ruleId: string) => {
      setCloneRuleId(ruleId);
      resetDialogKeyRef.current = resetDialogKeyRef.current + 1;
    },
    [setCloneRuleId],
  );

  const columns = useMemo(() => {
    return [
      ...(canUpdateOnlineEvaluationRules
        ? [generateSelectColumDef<EvaluatorsRule>()]
        : []),
      ...convertColumnDataToColumn<EvaluatorsRule, EvaluatorsRule>(
        DEFAULT_COLUMNS,
        {
          columnsOrder,
          selectedColumns,
          sortableColumns: sortableBy,
        },
      ),
      {
        accessorKey: "rule_traces",
        header: "",
        cell: RuleTracesCell,
        size: 100,
        enableResizing: false,
        enableHiding: false,
        enableSorting: false,
      } as ColumnDef<EvaluatorsRule>,
      {
        accessorKey: "rule_logs",
        header: "",
        cell: RuleLogsCell,
        size: 150,
        enableResizing: false,
        enableHiding: false,
        enableSorting: false,
      } as ColumnDef<EvaluatorsRule>,
      ...(canUpdateOnlineEvaluationRules
        ? [
            generateActionsColumDef<EvaluatorsRule>({
              cell: (props) => (
                <RuleRowActionsCell
                  {...props}
                  openEditDialog={handleOpenEditDialog}
                  openCloneDialog={handleOpenCloneDialog}
                />
              ),
            }),
          ]
        : []),
    ];
  }, [
    columnsOrder,
    selectedColumns,
    sortableBy,
    canUpdateOnlineEvaluationRules,
    handleOpenEditDialog,
    handleOpenCloneDialog,
  ]);

  const resizeConfig = useMemo(
    () => ({
      enabled: true,
      columnSizing: columnsWidth,
      onColumnResize: setColumnsWidth,
    }),
    [columnsWidth, setColumnsWidth],
  );

  const sortConfig = useMemo(
    () => ({
      enabled: true,
      enabledMultiSorting: false,
      sorting: sortedColumns,
      setSorting: setSortedColumns,
    }),
    [sortedColumns, setSortedColumns],
  );

  const handleNewRuleClick = useCallback(
    (type: UI_EVALUATORS_RULE_TYPE = UI_EVALUATORS_RULE_TYPE.llm_judge) => {
      setCreateRuleType(type);
      setOpenDialogForCreate(true);
      resetDialogKeyRef.current = resetDialogKeyRef.current + 1;
    },
    [],
  );

  const handleCloseDialog = useCallback(
    (open: boolean) => {
      setOpenDialogForCreate(open);
      if (!open) {
        setEditRuleId(undefined);
        setCloneRuleId(undefined);
      }
    },
    [setEditRuleId, setCloneRuleId],
  );

  const isTableLoading = isPending || (isPlaceholderData && rows.length === 0);
  const isEmpty = !isTableLoading && noData && rows.length === 0 && page === 1;

  return (
    <div className="flex min-h-full flex-col pt-4">
      <div className="mb-4 flex min-h-7 items-center justify-between">
        <h1 className="comet-body-accented truncate break-words">
          Online evaluation
        </h1>
        {canUpdateOnlineEvaluationRules && (
          <CreateRuleMenu onSelect={handleNewRuleClick} />
        )}
      </div>
      {isEmpty ? (
        <PageEmptyState
          lightImageUrl={emptyOnlineEvalLightUrl}
          darkImageUrl={emptyOnlineEvalDarkUrl}
          title="No online evaluations yet"
          description={
            "Create a rule to automatically score your model's outputs.\nDefine criteria, evaluate responses in real time, and track quality over time."
          }
          primaryAction={
            canUpdateOnlineEvaluationRules && (
              <CreateRuleMenu
                onSelect={handleNewRuleClick}
                label="Create your first rule"
                size="sm"
                align="start"
                data-testid="online-evaluation-empty-create-rule-button"
              />
            )
          }
          docsUrl={buildDocsUrl("/production/online-evaluation/rules")}
        />
      ) : (
        <>
          <div className="mb-4 flex flex-wrap items-center justify-between gap-x-8 gap-y-2">
            <div className="flex items-center gap-2">
              <SearchInput
                searchText={search as string}
                setSearchText={setSearch}
                placeholder="Search by ID"
                className="w-[320px]"
                dimension="sm"
              ></SearchInput>
              <FiltersButton
                columns={FILTER_COLUMNS}
                filters={filters}
                onChange={setFilters}
                layout="icon"
              />
            </div>
            <div className="flex items-center gap-2">
              {canUpdateOnlineEvaluationRules && (
                <>
                  <RulesActionsPanel rules={selectedRows} />
                  <Separator orientation="vertical" className="mx-2 h-4" />
                </>
              )}
              <ColumnsButton
                columns={DEFAULT_COLUMNS}
                selectedColumns={selectedColumns}
                onSelectionChange={setSelectedColumns}
                order={columnsOrder}
                onOrderChange={setColumnsOrder}
              ></ColumnsButton>
            </div>
          </div>
          <DataTable
            columns={columns}
            data={rows}
            sortConfig={sortConfig}
            resizeConfig={resizeConfig}
            selectionConfig={{
              rowSelection,
              setRowSelection,
            }}
            getRowId={getRowId}
            onRowClick={
              isJudgeAlignmentEnabled || canUpdateOnlineEvaluationRules
                ? handleRowClick
                : undefined
            }
            columnPinning={DEFAULT_COLUMN_PINNING}
            noData={<DataTableNoData title={noDataText} />}
            showSkeleton={isTableLoading}
            showLoadingOverlay={
              !isTableLoading && isPlaceholderData && isFetching
            }
          />
          <div className="py-4">
            <DataTablePagination
              page={page as number}
              pageChange={setPage}
              size={size as number}
              sizeChange={setSize}
              total={data?.total ?? 0}
            ></DataTablePagination>
          </div>
        </>
      )}
      <RuleEditorPanel
        key={`${resetDialogKeyRef.current}-${dialogRule?.id ?? ""}-${
          cloningRule ? "clone" : "edit"
        }`}
        open={isDialogOpen}
        setOpen={handleCloseDialog}
        projectId={projectId}
        ruleType={dialogRuleType}
        rule={dialogRule}
        isClone={!editingRule && Boolean(cloningRule)}
      />
      <EvaluationTracesSidebar projectId={projectId} />
    </div>
  );
};

export default OnlineEvaluationPage;
