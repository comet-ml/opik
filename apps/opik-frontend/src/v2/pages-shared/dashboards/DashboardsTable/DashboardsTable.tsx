import React, { useCallback, useMemo, useRef, useState } from "react";
import { keepPreviousData } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import {
  JsonParam,
  NumberParam,
  StringParam,
  useQueryParam,
} from "use-query-params";
import { ColumnSort } from "@tanstack/react-table";
import useLocalStorageState from "use-local-storage-state";
import { Plus } from "lucide-react";

import PageEmptyState from "@/shared/PageEmptyState/PageEmptyState";
import { buildDocsUrl } from "@/v2/lib/utils";
import emptyTestSuitesLightUrl from "/images/empty-test-suites-light.svg";
import emptyTestSuitesDarkUrl from "/images/empty-test-suites-dark.svg";
import DataTable from "@/shared/DataTable/DataTable";
import DataTableNoMatchingData from "@/shared/DataTableNoData/DataTableNoMatchingData";
import DataTablePagination from "@/shared/DataTablePagination/DataTablePagination";
import useDashboardsList from "@/api/dashboards/useDashboardsList";
import { getDashboardsByIds } from "@/api/dashboards/useDashboardsByIds";
import useInsightsViewsList from "@/api/insights-views/useInsightsViewsList";
import { getInsightsViewsByIds } from "@/api/insights-views/useInsightsViewsByIds";
import { DASHBOARDS_KEY, INSIGHTS_VIEWS_KEY } from "@/api/api";
import useDashboardsTablePinning from "@/v2/pages-shared/dashboards/hooks/useDashboardsTablePinning";
import useQueryParamAndLocalStorageState from "@/hooks/useQueryParamAndLocalStorageState";
import { Dashboard } from "@/types/dashboard";
import {
  DASHBOARDS_COLUMN_PINNING,
  DASHBOARDS_COLUMNS_ORDER_KEY,
  DASHBOARDS_COLUMNS_SORT_KEY,
  DASHBOARDS_COLUMNS_WIDTH_KEY,
  DASHBOARDS_DEFAULT_COLUMNS_ORDER,
  DASHBOARDS_DEFAULT_SELECTED_COLUMNS,
  DASHBOARDS_FILTERS_COLUMNS,
  DASHBOARDS_PAGINATION_SIZE_KEY,
  DASHBOARDS_SELECTED_COLUMNS_KEY,
  getDashboardsColumns,
} from "@/v2/pages-shared/dashboards/dashboardsTableColumns";
import DashboardDialog from "@/v2/pages-shared/dashboards/DashboardDialog/DashboardDialog";
import DashboardRowActionsCell, {
  DashboardRowActionsMeta,
} from "@/v2/pages-shared/dashboards/DashboardsTable/DashboardRowActionsCell";
import DashboardsActionsPanel from "@/v2/pages-shared/dashboards/DashboardsTable/DashboardsActionsPanel";
import { Button } from "@/ui/button";
import { Separator } from "@/ui/separator";
import { useActiveWorkspaceName } from "@/store/AppStore";
import SearchInput from "@/shared/SearchInput/SearchInput";
import ColumnsButton from "@/shared/ColumnsButton/ColumnsButton";
import FiltersButton from "@/shared/FiltersButton/FiltersButton";
import { COLUMN_NAME_ID } from "@/types/shared";
import { convertColumnDataToColumn, migrateSelectedColumns } from "@/lib/table";
import {
  generateActionsColumDef,
  generatePinColumDef,
  generateSelectColumDef,
  getRowId,
} from "@/shared/DataTable/utils";
import { usePermissions } from "@/contexts/PermissionsContext";
import { Filter } from "@/types/filters";
import { getDashboardLink } from "@/lib/dashboard/utils";

type DashboardsTableProps = {
  projectId?: string;
};

const EMPTY_STATE_DESCRIPTION = {
  workspace:
    "Build a cross-project dashboard to get a real-time view of your agents, metrics,\nand costs. Or explore a project to see detailed insights.",
  project:
    "Build a dashboard to track this project's traces, metrics and costs.",
};

const DashboardsTable: React.FunctionComponent<DashboardsTableProps> = ({
  projectId,
}) => {
  const navigate = useNavigate();
  const workspaceName = useActiveWorkspaceName();

  const columnsDef = useMemo(() => getDashboardsColumns(), []);

  const {
    permissions: {
      canCreateDashboards,
      canEditDashboards,
      canDeleteDashboards,
    },
  } = usePermissions();

  const resetDialogKeyRef = useRef(0);
  const [openDialog, setOpenDialog] = useState<boolean>(false);
  const [search = "", setSearch] = useQueryParam("search", StringParam, {
    updateType: "replaceIn",
  });
  const [filters = [], setFilters] = useQueryParam<Filter[]>(
    "filters",
    JsonParam,
    {
      updateType: "replaceIn",
    },
  );
  const [page = 1, setPage] = useQueryParam("page", NumberParam, {
    updateType: "replaceIn",
  });

  const [size, setSize] = useQueryParamAndLocalStorageState<
    number | null | undefined
  >({
    localStorageKey: DASHBOARDS_PAGINATION_SIZE_KEY,
    queryKey: "size",
    defaultValue: 10,
    queryParamConfig: NumberParam,
    syncQueryWithLocalStorageOnInit: true,
  });

  const [rowSelection = {}, setRowSelection] = useQueryParam(
    "selection",
    JsonParam,
    {
      updateType: "replaceIn",
    },
  );

  const [sortedColumns, setSortedColumns] = useQueryParamAndLocalStorageState<
    ColumnSort[]
  >({
    localStorageKey: DASHBOARDS_COLUMNS_SORT_KEY,
    queryKey: "sorting",
    defaultValue: [],
    queryParamConfig: JsonParam,
  });

  const listParams = {
    workspaceName,
    sorting: sortedColumns,
    search: search!,
    filters,
    page: page!,
    size: size!,
  };
  const workspaceList = useDashboardsList(listParams, {
    placeholderData: keepPreviousData,
    enabled: !projectId,
  });
  const projectList = useInsightsViewsList(
    { ...listParams, projectId },
    {
      placeholderData: keepPreviousData,
      enabled: Boolean(projectId),
    },
  );
  const { data, isPending, isPlaceholderData, isFetching } = projectId
    ? projectList
    : workspaceList;

  const loadedDashboards = useMemo(() => data?.content ?? [], [data?.content]);
  const { dashboards, pinningConfig } = useDashboardsTablePinning({
    projectId,
    rows: loadedDashboards,
    queryKey: projectId ? INSIGHTS_VIEWS_KEY : DASHBOARDS_KEY,
    fetchByIds: projectId ? getInsightsViewsByIds : getDashboardsByIds,
  });
  const sortableBy: string[] = useMemo(
    () => data?.sortable_by ?? [],
    [data?.sortable_by],
  );
  const total = data?.total ?? 0;
  const noData = !search && (!filters || filters.length === 0);

  const selectedDashboards = useMemo(() => {
    return dashboards.filter((dashboard) => rowSelection[dashboard.id]);
  }, [dashboards, rowSelection]);

  const [selectedColumns, setSelectedColumns] = useLocalStorageState<string[]>(
    DASHBOARDS_SELECTED_COLUMNS_KEY,
    {
      defaultValue: migrateSelectedColumns(
        DASHBOARDS_SELECTED_COLUMNS_KEY,
        DASHBOARDS_DEFAULT_SELECTED_COLUMNS,
        [COLUMN_NAME_ID],
      ),
    },
  );

  const [columnsOrder, setColumnsOrder] = useLocalStorageState<string[]>(
    DASHBOARDS_COLUMNS_ORDER_KEY,
    {
      defaultValue: DASHBOARDS_DEFAULT_COLUMNS_ORDER,
    },
  );

  const [columnsWidth, setColumnsWidth] = useLocalStorageState<
    Record<string, number>
  >(DASHBOARDS_COLUMNS_WIDTH_KEY, {
    defaultValue: {},
  });

  const hasActions =
    canEditDashboards || canCreateDashboards || canDeleteDashboards;

  const columns = useMemo(() => {
    return [
      ...(canDeleteDashboards ? [generateSelectColumDef<Dashboard>()] : []),
      generatePinColumDef<Dashboard>(),
      ...convertColumnDataToColumn<Dashboard, Dashboard>(columnsDef, {
        columnsOrder,
        selectedColumns,
        sortableColumns: sortableBy,
      }),
      ...(hasActions
        ? [
            generateActionsColumDef({
              cell: DashboardRowActionsCell,
              customMeta: { projectId } satisfies DashboardRowActionsMeta,
            }),
          ]
        : []),
    ];
  }, [
    selectedColumns,
    columnsOrder,
    columnsDef,
    sortableBy,
    canDeleteDashboards,
    hasActions,
    projectId,
  ]);

  const sortConfig = useMemo(
    () => ({
      enabled: true,
      sorting: sortedColumns,
      setSorting: setSortedColumns,
    }),
    [setSortedColumns, sortedColumns],
  );

  const resizeConfig = useMemo(
    () => ({
      enabled: true,
      columnSizing: columnsWidth,
      onColumnResize: setColumnsWidth,
    }),
    [columnsWidth, setColumnsWidth],
  );

  const handleRowClick = useCallback(
    (row: Dashboard) =>
      navigate(getDashboardLink(workspaceName, row.id, projectId)),
    [navigate, workspaceName, projectId],
  );

  const handleNewDashboardClick = useCallback(() => {
    setOpenDialog(true);
    resetDialogKeyRef.current = resetDialogKeyRef.current + 1;
  }, []);

  const isTableLoading =
    isPending || (isPlaceholderData && dashboards.length === 0);
  const isEmpty = !isTableLoading && noData && dashboards.length === 0;

  return (
    <div className="flex min-h-full flex-col pt-4">
      <div className="mb-4 flex min-h-7 items-center justify-between">
        <h1 className="comet-body-accented truncate break-words">Dashboards</h1>
        {canCreateDashboards && (
          <Button variant="default" size="xs" onClick={handleNewDashboardClick}>
            <Plus className="mr-1 size-4" />
            Create dashboard
          </Button>
        )}
      </div>
      {isEmpty ? (
        <PageEmptyState
          lightImageUrl={emptyTestSuitesLightUrl}
          darkImageUrl={emptyTestSuitesDarkUrl}
          title="No dashboards yet"
          description={
            EMPTY_STATE_DESCRIPTION[projectId ? "project" : "workspace"]
          }
          primaryActionLabel={
            canCreateDashboards ? "Create your first dashboard" : undefined
          }
          onPrimaryAction={
            canCreateDashboards ? handleNewDashboardClick : undefined
          }
          docsUrl={buildDocsUrl("/tracing/dashboards/dashboards")}
        />
      ) : (
        <>
          <div className="mb-4 flex items-center justify-between gap-8">
            <div className="flex items-center gap-2">
              <SearchInput
                searchText={search!}
                setSearchText={setSearch}
                placeholder="Search by name"
                className="w-[320px]"
                dimension="sm"
              ></SearchInput>
              <FiltersButton
                columns={DASHBOARDS_FILTERS_COLUMNS}
                filters={filters!}
                onChange={setFilters}
              />
            </div>
            <div className="flex items-center gap-2">
              {canDeleteDashboards && (
                <>
                  <DashboardsActionsPanel
                    dashboards={selectedDashboards}
                    projectId={projectId}
                  />
                  <Separator orientation="vertical" className="mx-2 h-4" />
                </>
              )}
              <ColumnsButton
                columns={columnsDef}
                selectedColumns={selectedColumns}
                onSelectionChange={setSelectedColumns}
                order={columnsOrder}
                onOrderChange={setColumnsOrder}
              ></ColumnsButton>
            </div>
          </div>
          <DataTable
            columns={columns}
            data={dashboards}
            onRowClick={handleRowClick}
            sortConfig={sortConfig}
            resizeConfig={resizeConfig}
            selectionConfig={{
              rowSelection,
              setRowSelection,
            }}
            getRowId={getRowId}
            pinningConfig={pinningConfig}
            columnPinning={DASHBOARDS_COLUMN_PINNING}
            noData={<DataTableNoMatchingData />}
            showSkeleton={isTableLoading}
            showLoadingOverlay={
              !isTableLoading && isPlaceholderData && isFetching
            }
          />
          <div className="py-4">
            {data && (
              <DataTablePagination
                page={page!}
                pageChange={setPage}
                size={size!}
                sizeChange={setSize}
                total={total}
              ></DataTablePagination>
            )}
          </div>
        </>
      )}
      <DashboardDialog
        mode="create"
        projectId={projectId}
        key={resetDialogKeyRef.current}
        open={openDialog}
        setOpen={setOpenDialog}
      />
    </div>
  );
};

export default DashboardsTable;
