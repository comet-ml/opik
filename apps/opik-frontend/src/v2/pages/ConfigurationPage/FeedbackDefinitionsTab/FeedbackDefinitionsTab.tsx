import React, { useCallback, useMemo, useRef, useState } from "react";
import { keepPreviousData } from "@tanstack/react-query";
import useLocalStorageState from "use-local-storage-state";
import capitalize from "lodash/capitalize";
import { Plus } from "lucide-react";

import useFeedbackDefinitionsList from "@/api/feedback-definitions/useFeedbackDefinitionsList";
import AddEditFeedbackDefinitionDialog from "@/v2/pages-shared/datasets/AddEditFeedbackDefinitionDialog/AddEditFeedbackDefinitionDialog";
import FeedbackDefinitionsValueCell from "@/shared/DataTableCells/FeedbackDefinitionsValueCell";
import FeedbackDefinitionsRowActionsCell from "@/v2/pages/ConfigurationPage/FeedbackDefinitionsTab/FeedbackDefinitionsRowActionsCell";
import DataTable from "@/shared/DataTable/DataTable";
import DataTablePagination from "@/shared/DataTablePagination/DataTablePagination";
import DataTableEmptyContent from "@/shared/DataTableNoData/DataTableEmptyContent";
import DataTableNoMatchingData from "@/shared/DataTableNoData/DataTableNoMatchingData";
import TagCell from "@/shared/DataTableCells/TagCell";
import IdCell from "@/shared/DataTableCells/IdCell";
import SearchInput from "@/shared/SearchInput/SearchInput";
import { Button } from "@/ui/button";
import useAppStore from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";
import { FeedbackDefinition } from "@/types/feedback-definitions";
import {
  COLUMN_ID_ID,
  COLUMN_NAME_ID,
  COLUMN_SELECT_ID,
  COLUMN_TYPE,
  ColumnData,
} from "@/types/shared";
import { convertColumnDataToColumn, migrateSelectedColumns } from "@/lib/table";
import TimeCell from "@/shared/DataTableCells/TimeCell";
import ColumnsButton from "@/shared/ColumnsButton/ColumnsButton";
import { ColumnPinningState, RowSelectionState } from "@tanstack/react-table";
import {
  generateActionsColumDef,
  generateSelectColumDef,
} from "@/shared/DataTable/utils";
import { Separator } from "@/ui/separator";
import FeedbackDefinitionsActionsPanel from "@/v2/pages/ConfigurationPage/FeedbackDefinitionsTab/FeedbackDefinitionsActionsPanel";
import FeedbackScoreNameCell from "@/shared/DataTableCells/FeedbackScoreNameCell";

export const getRowId = (f: FeedbackDefinition) => f.id;

const SELECTED_COLUMNS_KEY = "feedback-definitions-selected-columns";
const SELECTED_COLUMNS_KEY_V2 = `${SELECTED_COLUMNS_KEY}-v2`;
const COLUMNS_WIDTH_KEY = "feedback-definitions-columns-width";
const COLUMNS_ORDER_KEY = "feedback-definitions-columns-order";
const PAGINATION_SIZE_KEY = "feedback-definitions-pagination-size";

export const DEFAULT_COLUMNS: ColumnData<FeedbackDefinition>[] = [
  {
    id: COLUMN_NAME_ID,
    label: "Feedback score",
    type: COLUMN_TYPE.numberDictionary,
    cell: FeedbackScoreNameCell as never,
    sortable: true,
  },
  {
    id: COLUMN_ID_ID,
    label: "ID",
    type: COLUMN_TYPE.string,
    cell: IdCell as never,
  },
  {
    id: "description",
    label: "Description",
    type: COLUMN_TYPE.string,
  },
  {
    id: "type",
    label: "Type",
    type: COLUMN_TYPE.string,
    accessorFn: (row) => capitalize(row.type),
    cell: TagCell as never,
  },
  {
    id: "values",
    label: "Values",
    type: COLUMN_TYPE.string,
    cell: FeedbackDefinitionsValueCell as never,
  },
  {
    id: "created_at",
    label: "Created",
    type: COLUMN_TYPE.time,
    cell: TimeCell as never,
  },
  {
    id: "created_by",
    label: "Created by",
    type: COLUMN_TYPE.string,
  },
];

export const DEFAULT_COLUMN_PINNING: ColumnPinningState = {
  left: [COLUMN_SELECT_ID],
  right: [],
};

export const DEFAULT_SELECTED_COLUMNS: string[] = [
  COLUMN_NAME_ID,
  "type",
  "values",
];

const DEFAULT_COLUMNS_ORDER: string[] = [
  COLUMN_ID_ID,
  COLUMN_NAME_ID,
  "description",
  "type",
  "values",
  "created_at",
  "created_by",
];

const FeedbackDefinitionsTab: React.FunctionComponent = () => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);

  const newFeedbackDefinitionDialogKeyRef = useRef(0);
  const [openDialog, setOpenDialog] = useState<boolean>(false);

  const [search, setSearch] = useState("");
  const [page, setPage] = useState(1);
  const [size, setSize] = useLocalStorageState<number>(PAGINATION_SIZE_KEY, {
    defaultValue: 10,
  });

  const [rowSelection, setRowSelection] = useState<RowSelectionState>({});

  const { data, isPending, isPlaceholderData, isFetching } =
    useFeedbackDefinitionsList(
      {
        workspaceName,
        search,
        page,
        size,
      },
      {
        placeholderData: keepPreviousData,
        refetchInterval: 30000,
      },
    );

  const {
    permissions: { canUpdateFeedbackDefinitions },
  } = usePermissions();

  const feedbackDefinitions = useMemo(
    () => data?.content ?? [],
    [data?.content],
  );
  const total = data?.total ?? 0;
  const noData = !search;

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

  const selectedRows: FeedbackDefinition[] = useMemo(() => {
    return feedbackDefinitions.filter((row) => rowSelection[row.id]);
  }, [rowSelection, feedbackDefinitions]);

  const columns = useMemo(() => {
    return [
      ...(canUpdateFeedbackDefinitions
        ? [generateSelectColumDef<FeedbackDefinition>()]
        : []),
      ...convertColumnDataToColumn<FeedbackDefinition, FeedbackDefinition>(
        DEFAULT_COLUMNS,
        {
          columnsOrder,
          selectedColumns,
        },
      ),
      ...(canUpdateFeedbackDefinitions
        ? [generateActionsColumDef({ cell: FeedbackDefinitionsRowActionsCell })]
        : []),
    ];
  }, [columnsOrder, selectedColumns, canUpdateFeedbackDefinitions]);

  const resizeConfig = useMemo(
    () => ({
      enabled: true,
      columnSizing: columnsWidth,
      onColumnResize: setColumnsWidth,
    }),
    [columnsWidth, setColumnsWidth],
  );

  const handleNewFeedbackDefinitionClick = useCallback(() => {
    setOpenDialog(true);
    newFeedbackDefinitionDialogKeyRef.current =
      newFeedbackDefinitionDialogKeyRef.current + 1;
  }, []);

  const isTableLoading =
    isPending || (isPlaceholderData && feedbackDefinitions.length === 0);

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h2 className="comet-title-xs">Feedback definitions</h2>
        {canUpdateFeedbackDefinitions && (
          <Button
            variant="default"
            size="xs"
            onClick={handleNewFeedbackDefinitionClick}
          >
            <Plus className="mr-1 size-4" />
            Create feedback definition
          </Button>
        )}
      </div>
      <div className="mb-4 flex items-center justify-between gap-8">
        <SearchInput
          searchText={search}
          setSearchText={setSearch}
          placeholder="Search by name"
          className="w-[320px]"
          dimension="sm"
        ></SearchInput>

        <div className="flex items-center gap-2">
          {canUpdateFeedbackDefinitions && (
            <>
              <FeedbackDefinitionsActionsPanel
                feedbackDefinitions={selectedRows}
              />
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
        data={feedbackDefinitions}
        resizeConfig={resizeConfig}
        selectionConfig={{
          rowSelection,
          setRowSelection,
        }}
        getRowId={getRowId}
        columnPinning={DEFAULT_COLUMN_PINNING}
        noData={
          noData ? (
            <DataTableEmptyContent
              title="No feedback definitions yet"
              description="Create a feedback definition to start evaluating your agent."
            >
              {canUpdateFeedbackDefinitions && (
                <button
                  onClick={handleNewFeedbackDefinitionClick}
                  className="comet-body-s underline underline-offset-4 hover:text-primary"
                >
                  Add feedback definition
                </button>
              )}
            </DataTableEmptyContent>
          ) : (
            <DataTableNoMatchingData />
          )
        }
        showSkeleton={isTableLoading}
        showLoadingOverlay={!isTableLoading && isPlaceholderData && isFetching}
      />
      <div className="py-4">
        <DataTablePagination
          page={page}
          pageChange={setPage}
          size={size}
          sizeChange={setSize}
          total={total}
        ></DataTablePagination>
      </div>
      <AddEditFeedbackDefinitionDialog
        key={newFeedbackDefinitionDialogKeyRef.current}
        open={openDialog}
        setOpen={setOpenDialog}
      />
    </div>
  );
};

export default FeedbackDefinitionsTab;
