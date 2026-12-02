import React, { useCallback, useEffect, useMemo, useState } from "react";
import { keepPreviousData } from "@tanstack/react-query";
import { ColumnSort } from "@tanstack/react-table";
import {
  JsonParam,
  NumberParam,
  StringParam,
  useQueryParam,
} from "use-query-params";
import useLocalStorageState from "use-local-storage-state";
import { Plus } from "lucide-react";

import { Button } from "@/ui/button";
import { useToast } from "@/ui/use-toast";
import { getApiErrorMessage } from "@/lib/api-error";
import { Label } from "@/ui/label";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/ui/select";
import { Separator } from "@/ui/separator";
import { Switch } from "@/ui/switch";
import useAppStore from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";
import NoData from "@/shared/NoData/NoData";
import PageEmptyState from "@/shared/PageEmptyState/PageEmptyState";
import { buildDocsUrl } from "@/v2/lib/utils";
import emptyAlertsLightUrl from "/images/empty-alerts-light.svg";
import emptyAlertsDarkUrl from "/images/empty-alerts-dark.svg";
import DataTable from "@/shared/DataTable/DataTable";
import DataTableNoMatchingData from "@/shared/DataTableNoData/DataTableNoMatchingData";
import DataTablePagination from "@/shared/DataTablePagination/DataTablePagination";
import ColumnsButton from "@/shared/ColumnsButton/ColumnsButton";
import RefreshButton from "@/shared/RefreshButton/RefreshButton";
import SearchInput from "@/shared/SearchInput/SearchInput";
import IdCell from "@/shared/DataTableCells/IdCell";
import TextCell from "@/shared/DataTableCells/TextCell";
import TimeCell from "@/shared/DataTableCells/TimeCell";
import { generateActionsColumDef, getRowId } from "@/shared/DataTable/utils";
import { convertColumnDataToColumn } from "@/lib/table";
import useQueryParamAndLocalStorageState from "@/hooks/useQueryParamAndLocalStorageState";
import { COLUMN_NAME_ID, COLUMN_TYPE, ColumnData } from "@/types/shared";
import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailModel,
} from "@/types/guardrails";
import useGuardrailModelsList from "@/api/guardrail-models/useGuardrailModelsList";
import useGuardrailModelById from "@/api/guardrail-models/useGuardrailModelById";
import useGuardrailPoliciesList from "@/api/guardrail-policies/useGuardrailPoliciesList";
import {
  formatAccuracy,
  getHoldoutAccuracy,
  isModelTraining,
} from "@/lib/guardrail-models";
import {
  GUARDRAIL_MODEL_POLL_INTERVAL,
  GuardrailTrainingRunStatusLabelMap,
} from "@/constants/guardrail-models";
import {
  GUARDRAILS_MODEL_PARAM,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";
import useCreateActionOnArrival from "@/v2/pages/GuardrailsPage/useCreateActionOnArrival";
import ModelStatusCell from "@/v2/pages/GuardrailsPage/ModelsTab/ModelStatusCell";
import GuardrailModelRowActionsCell, {
  GuardrailModelRowActionsMeta,
} from "@/v2/pages/GuardrailsPage/ModelsTab/GuardrailModelRowActionsCell";
import GuardrailModelPanel from "@/v2/pages-shared/guardrails/GuardrailModelPanel/GuardrailModelPanel";
import TrainGuardrailModelPanel from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainGuardrailModelPanel";

const DOCS_URL = buildDocsUrl("/guardrails/guardrails");

const SELECTED_COLUMNS_KEY = "guardrail-models-selected-columns";
const COLUMNS_WIDTH_KEY = "guardrail-models-columns-width";
const COLUMNS_ORDER_KEY = "guardrail-models-columns-order";
const COLUMNS_SORT_KEY = "guardrail-models-columns-sort";
const PAGINATION_SIZE_KEY = "guardrail-models-pagination-size";

/**
 * Policies are fetched in one page so "which rules use this model" is the whole answer rather than
 * the answer for the first page; a workspace holds few policies.
 */
const POLICY_LOOKUP_PAGE_SIZE = 1000;

const ANY_STATUS = "any";

const DEFAULT_SELECTED_COLUMNS: string[] = [
  COLUMN_NAME_ID,
  "status",
  "accuracy",
  "description",
  "last_updated_at",
];

const DEFAULT_COLUMNS_ORDER: string[] = [
  COLUMN_NAME_ID,
  "status",
  "accuracy",
  "description",
  "created_at",
  "created_by",
  "last_updated_at",
];

const RUN_STATUSES = Object.values(GUARDRAIL_TRAINING_RUN_STATUS);

/** The Models tab: the workspace's fine-tuned models, and the panels they are created and read in. */
const ModelsTab: React.FunctionComponent = () => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { toast } = useToast();
  const {
    permissions: { canConfigureWorkspaceSettings },
  } = usePermissions();

  const [openCreatePanel, setOpenCreatePanel] = useState(false);

  // Which model is open, in the URL: a model has no route of its own.
  const [openedModelId, setOpenedModelId] = useQueryParam(
    GUARDRAILS_MODEL_PARAM,
    StringParam,
    { updateType: "replaceIn" },
  );

  // Its own parameters, so the two tabs' lists do not share a page or a search in the URL.
  const [search = "", setSearch] = useQueryParam("modelSearch", StringParam, {
    updateType: "replaceIn",
  });
  const [page = 1, setPage] = useQueryParam("modelPage", NumberParam, {
    updateType: "replaceIn",
  });
  const [usableOnly = false, setUsableOnly] = useQueryParam(
    "usableOnly",
    StringParam,
    { updateType: "replaceIn" },
  );
  const [runStatus, setRunStatus] = useQueryParam("runStatus", StringParam, {
    updateType: "replaceIn",
  });

  const [size, setSize] = useQueryParamAndLocalStorageState<
    number | null | undefined
  >({
    localStorageKey: PAGINATION_SIZE_KEY,
    queryKey: "modelSize",
    defaultValue: 10,
    queryParamConfig: NumberParam,
    syncQueryWithLocalStorageOnInit: true,
  });

  const [sortedColumns, setSortedColumns] = useQueryParamAndLocalStorageState<
    ColumnSort[]
  >({
    localStorageKey: COLUMNS_SORT_KEY,
    queryKey: "modelSorting",
    defaultValue: [],
    queryParamConfig: JsonParam,
  });

  const handleCreateClick = useCallback(() => setOpenCreatePanel(true), []);
  // How the rule editor's "Fine-tune a model" link asks for the panel: through the URL.
  useCreateActionOnArrival(GUARDRAILS_TABS.MODELS, handleCreateClick);

  const latestRunStatus = RUN_STATUSES.find((status) => status === runStatus);

  const { data, isPending, isPlaceholderData, isFetching, isError, refetch } =
    useGuardrailModelsList(
      {
        workspaceName,
        sorting: sortedColumns,
        search: search!,
        usableOnly: usableOnly === "true",
        latestRunStatus,
        page: page!,
        size: size!,
      },
      {
        placeholderData: keepPreviousData,
        // Asked after again while a run is in flight, so the chips advance without a reload.
        refetchInterval: (query) =>
          query.state.data?.content.some(isModelTraining)
            ? GUARDRAIL_MODEL_POLL_INTERVAL
            : false,
      },
    );

  const models = useMemo(() => data?.content ?? [], [data?.content]);
  const sortableBy: string[] = useMemo(
    () => data?.sortable_by ?? [],
    [data?.sortable_by],
  );
  const total = data?.total ?? 0;

  const { data: policiesData } = useGuardrailPoliciesList({
    workspaceName,
    page: 1,
    size: POLICY_LOOKUP_PAGE_SIZE,
  });
  const policies = useMemo(
    () => policiesData?.content ?? [],
    [policiesData?.content],
  );

  const modelOnPage = useMemo(
    () => models.find((model) => model.id === openedModelId),
    [models, openedModelId],
  );

  // Looked up by id only once the list has answered without it: a link to a model on another page,
  // or filtered out, still opens.
  const isModelLookupEnabled =
    Boolean(openedModelId) && !isPending && !modelOnPage;
  const {
    data: fetchedModel,
    error: modelLookupError,
    isFetching: isModelLookupFetching,
  } = useGuardrailModelById(
    { modelId: openedModelId! },
    { enabled: isModelLookupEnabled },
  );

  // A link to a model that was deleted, or that failed to load, drops the id from the URL rather
  // than leaving a panel that never opens. Only the lookup that just ran counts.
  useEffect(() => {
    if (!modelLookupError || !isModelLookupEnabled || isModelLookupFetching)
      return;

    setOpenedModelId(undefined);
    toast({
      title: "Model could not be opened",
      description: getApiErrorMessage(
        modelLookupError,
        "Failed to load the model",
      ),
      variant: "destructive",
    });
  }, [
    modelLookupError,
    isModelLookupEnabled,
    isModelLookupFetching,
    setOpenedModelId,
    toast,
  ]);

  // The last copy of the open model seen, so the panel stays while a refetch moves the model off
  // this page; the panel reads the model by id itself while open.
  const latestOpenedModel = modelOnPage ?? fetchedModel;
  const [lastOpenedModel, setLastOpenedModel] = useState<GuardrailModel>();
  useEffect(() => {
    if (latestOpenedModel) setLastOpenedModel(latestOpenedModel);
  }, [latestOpenedModel]);
  const openedModel =
    latestOpenedModel ??
    (lastOpenedModel?.id === openedModelId ? lastOpenedModel : undefined);

  const columnsDef: ColumnData<GuardrailModel>[] = useMemo(
    () => [
      {
        id: COLUMN_NAME_ID,
        label: "Name",
        type: COLUMN_TYPE.string,
        cell: TextCell as never,
        sortable: true,
      },
      {
        id: "id",
        label: "ID",
        type: COLUMN_TYPE.string,
        cell: IdCell as never,
      },
      {
        id: "status",
        label: "Status",
        type: COLUMN_TYPE.category,
        cell: ModelStatusCell as never,
      },
      {
        id: "accuracy",
        label: "Held-out accuracy",
        type: COLUMN_TYPE.string,
        accessorFn: (row) => {
          const accuracy = getHoldoutAccuracy(row.serving_run);
          return accuracy.measured ? formatAccuracy(accuracy.value) : "";
        },
      },
      {
        id: "description",
        label: "Description",
        type: COLUMN_TYPE.string,
      },
      {
        id: "created_at",
        label: "Created",
        type: COLUMN_TYPE.time,
        cell: TimeCell as never,
        sortable: true,
      },
      {
        id: "created_by",
        label: "Created by",
        type: COLUMN_TYPE.string,
      },
      {
        id: "last_updated_at",
        label: "Last updated",
        type: COLUMN_TYPE.time,
        cell: TimeCell as never,
        sortable: true,
      },
    ],
    [],
  );

  const [selectedColumns, setSelectedColumns] = useLocalStorageState<string[]>(
    SELECTED_COLUMNS_KEY,
    { defaultValue: DEFAULT_SELECTED_COLUMNS },
  );
  const [columnsOrder, setColumnsOrder] = useLocalStorageState<string[]>(
    COLUMNS_ORDER_KEY,
    { defaultValue: DEFAULT_COLUMNS_ORDER },
  );
  const [columnsWidth, setColumnsWidth] = useLocalStorageState<
    Record<string, number>
  >(COLUMNS_WIDTH_KEY, { defaultValue: {} });

  const handleOpenModel = useCallback(
    (model: GuardrailModel) => setOpenedModelId(model.id),
    [setOpenedModelId],
  );

  const columns = useMemo(
    () => [
      ...convertColumnDataToColumn<GuardrailModel, GuardrailModel>(columnsDef, {
        columnsOrder,
        selectedColumns,
        sortableColumns: sortableBy,
      }),
      ...(canConfigureWorkspaceSettings
        ? [
            generateActionsColumDef({
              cell: GuardrailModelRowActionsCell,
              customMeta: {
                policies,
                onOpen: handleOpenModel,
              } satisfies GuardrailModelRowActionsMeta,
            }),
          ]
        : []),
    ],
    [
      columnsDef,
      columnsOrder,
      selectedColumns,
      sortableBy,
      canConfigureWorkspaceSettings,
      policies,
      handleOpenModel,
    ],
  );

  const sortConfig = useMemo(
    () => ({
      enabled: true,
      sorting: sortedColumns,
      setSorting: setSortedColumns,
    }),
    [sortedColumns, setSortedColumns],
  );

  const resizeConfig = useMemo(
    () => ({
      enabled: true,
      columnSizing: columnsWidth,
      onColumnResize: setColumnsWidth,
    }),
    [columnsWidth, setColumnsWidth],
  );

  const handleClosePanel = useCallback(
    (open: boolean) => {
      if (!open) setOpenedModelId(undefined);
    },
    [setOpenedModelId],
  );

  const isFiltered = Boolean(
    search || usableOnly === "true" || latestRunStatus,
  );
  const isTableLoading =
    isPending || (isPlaceholderData && models.length === 0);
  // Only a workspace with no models at all is empty: a filter can leave a page with none.
  const isEmpty = !isTableLoading && !isError && !isFiltered && total === 0;
  const isLoadError = isError && !data;

  return (
    <div className="flex min-h-full flex-col">
      <div className="mb-4 flex items-center justify-between gap-4">
        <h1 className="comet-body-accented truncate break-words">Models</h1>
        {!isEmpty && canConfigureWorkspaceSettings && (
          <Button variant="default" size="xs" onClick={handleCreateClick}>
            <Plus className="mr-1 size-4" />
            Fine-tune a model
          </Button>
        )}
      </div>
      {isLoadError ? (
        <NoData
          title="Models could not be loaded"
          message="Something went wrong while loading the guardrail models."
        >
          <Button className="mt-5" onClick={() => refetch()}>
            Try again
          </Button>
        </NoData>
      ) : isEmpty ? (
        <PageEmptyState
          lightImageUrl={emptyAlertsLightUrl}
          darkImageUrl={emptyAlertsDarkUrl}
          title="No models yet"
          description={
            "A model answers one yes/no question about a text, trained on your own labelled examples,\nso a custom classifier rule can enforce your team's judgement rather than a general one."
          }
          {...(canConfigureWorkspaceSettings && {
            primaryActionLabel: "Fine-tune your first model",
            onPrimaryAction: handleCreateClick,
          })}
          docsUrl={DOCS_URL}
        />
      ) : (
        <>
          <div className="mb-2 flex flex-wrap items-center gap-2">
            <SearchInput
              searchText={search!}
              setSearchText={setSearch}
              placeholder="Search"
              className="w-[200px] shrink-0"
              dimension="xs"
            ></SearchInput>
            <Select
              value={latestRunStatus ?? ANY_STATUS}
              onValueChange={(value) =>
                setRunStatus(value === ANY_STATUS ? undefined : value)
              }
            >
              <SelectTrigger className="h-8 w-[180px]">
                <SelectValue placeholder="Any status" />
              </SelectTrigger>
              <SelectContent>
                <SelectItem value={ANY_STATUS}>Any latest run</SelectItem>
                {RUN_STATUSES.map((status) => (
                  <SelectItem key={status} value={status}>
                    Latest run{" "}
                    {GuardrailTrainingRunStatusLabelMap[status].toLowerCase()}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
            <Label className="flex cursor-pointer items-center gap-2 font-normal">
              <Switch
                size="sm"
                checked={usableOnly === "true"}
                onCheckedChange={(checked) =>
                  setUsableOnly(checked ? "true" : undefined)
                }
              />
              <span className="comet-body-s">Active only</span>
            </Label>
            <div className="flex flex-1 shrink-0 items-center justify-end gap-2">
              <ColumnsButton
                columns={columnsDef}
                selectedColumns={selectedColumns}
                onSelectionChange={setSelectedColumns}
                order={columnsOrder}
                onOrderChange={setColumnsOrder}
                layout="labeled"
                size="2xs"
              ></ColumnsButton>
              <Separator orientation="vertical" className="mx-[2px] h-4" />
              <RefreshButton
                tooltip="Refresh models list"
                isFetching={isFetching}
                onRefresh={refetch}
                size="icon-2xs"
              />
            </div>
          </div>
          <DataTable
            columns={columns}
            data={models}
            onRowClick={handleOpenModel}
            sortConfig={sortConfig}
            resizeConfig={resizeConfig}
            getRowId={getRowId}
            noData={<DataTableNoMatchingData />}
            showSkeleton={isTableLoading}
            showLoadingOverlay={
              !isTableLoading && isPlaceholderData && isFetching
            }
          />
          <div className="py-4">
            <DataTablePagination
              page={page!}
              pageChange={setPage}
              size={size!}
              sizeChange={setSize}
              total={total}
            ></DataTablePagination>
          </div>
        </>
      )}
      <TrainGuardrailModelPanel
        open={openCreatePanel}
        setOpen={setOpenCreatePanel}
      />
      {openedModel && (
        <GuardrailModelPanel
          model={openedModel}
          policies={policies}
          open={Boolean(openedModelId)}
          setOpen={handleClosePanel}
        />
      )}
    </div>
  );
};

export default ModelsTab;
