import { ColumnPinningState } from "@tanstack/react-table";
import IdCell from "@/shared/DataTableCells/IdCell";
import TextCell from "@/shared/DataTableCells/TextCell";
import TimeCell from "@/shared/DataTableCells/TimeCell";
import { Dashboard } from "@/types/dashboard";
import {
  COLUMN_NAME_ID,
  COLUMN_PIN_ID,
  COLUMN_SELECT_ID,
  COLUMN_TYPE,
  ColumnData,
} from "@/types/shared";

export const DASHBOARDS_SELECTED_COLUMNS_KEY = "dashboards-selected-columns-v2";
export const DASHBOARDS_COLUMNS_WIDTH_KEY = "dashboards-columns-width";
export const DASHBOARDS_COLUMNS_ORDER_KEY = "dashboards-columns-order";
export const DASHBOARDS_COLUMNS_SORT_KEY = "dashboards-columns-sort";
export const DASHBOARDS_PAGINATION_SIZE_KEY = "dashboards-pagination-size";

export const DASHBOARDS_COLUMN_PINNING: ColumnPinningState = {
  left: [COLUMN_SELECT_ID, COLUMN_PIN_ID],
  right: [],
};

export const DASHBOARDS_DEFAULT_SELECTED_COLUMNS: string[] = [
  COLUMN_NAME_ID,
  "description",
  "last_updated_at",
];

export const DASHBOARDS_DEFAULT_COLUMNS_ORDER: string[] = [
  COLUMN_NAME_ID,
  "description",
  "created_by",
  "last_updated_at",
  "created_at",
];

export const DASHBOARDS_FILTERS_COLUMNS: ColumnData<Dashboard>[] = [
  {
    id: COLUMN_NAME_ID,
    label: "Name",
    type: COLUMN_TYPE.string,
  },
  {
    id: "description",
    label: "Description",
    type: COLUMN_TYPE.string,
  },
  {
    id: "last_updated_at",
    label: "Last updated",
    type: COLUMN_TYPE.time,
  },
  {
    id: "created_at",
    label: "Created",
    type: COLUMN_TYPE.time,
  },
  {
    id: "created_by",
    label: "Created by",
    type: COLUMN_TYPE.string,
  },
];

export const getDashboardsColumns = (
  nameCell: unknown = TextCell,
): ColumnData<Dashboard>[] => [
  {
    id: COLUMN_NAME_ID,
    label: "Name",
    type: COLUMN_TYPE.string,
    cell: nameCell as never,
    sortable: true,
  },
  {
    id: "id",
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
    id: "last_updated_at",
    label: "Last updated",
    type: COLUMN_TYPE.time,
    cell: TimeCell as never,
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
