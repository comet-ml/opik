import React, { ReactNode, useMemo, useState } from "react";
import {
  Cell,
  ColumnDef,
  ColumnPinningState,
  ColumnSizingState,
  ColumnSort,
  ExpandedState,
  flexRender,
  getCoreRowModel,
  getExpandedRowModel,
  getGroupedRowModel,
  GroupingState,
  Row,
  RowData,
  RowPinningState,
  RowSelectionState,
  TableMeta,
  useReactTable,
} from "@tanstack/react-table";
import isFunction from "lodash/isFunction";
import isBoolean from "lodash/isBoolean";

import { Table, TableCell, TableHead, TableHeader, TableRow } from "@/ui/table";
import DataTableColumnResizer, {
  DataTableCellResizer,
  getCanResizeHeader,
} from "@/shared/DataTable/DataTableColumnResizer";
import DataTableTooltipContext from "@/shared/DataTable/DataTableTooltipContext";
import DataTableWrapper, {
  DataTableWrapperProps,
} from "@/shared/DataTable/DataTableWrapper";
import DataTableBody, {
  DataTableBodyProps,
  RowVirtualizationConfig,
} from "@/shared/DataTable/DataTableBody";
import DataTableSkeletonBody from "@/shared/DataTable/DataTableSkeletonBody";
import {
  CELL_HORIZONTAL_ALIGNMENT,
  CELL_VERTICAL_ALIGNMENT,
  COLUMN_TYPE,
  Explainer,
  ColumnsStatistic,
  HeaderIconType,
  OnChangeFn,
  COLUMN_ACTIONS_ID,
  COLUMN_PIN_ID,
  COLUMN_SELECT_ID,
  ROW_HEIGHT,
} from "@/types/shared";
import {
  calculateHeightStyle,
  computePinnedColumnIds,
  getCommonPinningClasses,
  getCommonPinningStyles,
} from "@/shared/DataTable/utils";
import { TABLE_HEADER_Z_INDEX } from "@/constants/shared";
import { cn } from "@/lib/utils";
import {
  STICKY_ATTRIBUTE_VERTICAL,
  STICKY_DIRECTION,
} from "@/shared/PageBodyStickyContainer/PageBodyStickyContainer";
import { useObserveResizeNode } from "@/hooks/useObserveResizeNode";
import useCustomRowClick from "@/shared/DataTable/useCustomRowClick";
import useColumnVirtualization, {
  ColumnVirtualizationConfig,
  ColumnSpacerCell,
  getColumnWidths,
  isColumnSpacer,
  sliceColumnWindow,
  sliceColumnWindowHeaders,
} from "@/shared/DataTable/columnVirtualization";

const FIXED_WIDTH_COLUMN_IDS = new Set([
  COLUMN_SELECT_ID,
  COLUMN_PIN_ID,
  COLUMN_ACTIONS_ID,
]);

declare module "@tanstack/react-table" {
  interface TableMeta<TData extends RowData> {
    columnsStatistic?: ColumnsStatistic;
    rowHeight: ROW_HEIGHT;
    rowHeightStyle: React.CSSProperties;
    onCommentsReply?: (row: TData, idx?: number) => void;
    subRowHighlightColor?: string;
    aggregationMap?: Record<string, unknown>;
    projectId?: string;
    projectName?: string;
  }

  export interface ColumnMeta<TData extends RowData, TValue> {
    type?: COLUMN_TYPE;
    header?: string;
    headerCheckbox?: boolean;
    iconType?: HeaderIconType;
    verticalAlignment?: CELL_VERTICAL_ALIGNMENT;
    horizontalAlignment?: CELL_HORIZONTAL_ALIGNMENT;
    overrideRowHeight?: ROW_HEIGHT;
    statisticKey?: string;
    statisticDataFormater?: (value: number) => string;
    explainer?: Explainer;
    custom?: object;
    overlay?: boolean;
  }
}

interface SortConfig {
  enabled: boolean;
  enabledMultiSorting?: boolean;
  sorting: ColumnSort[];
  setSorting: OnChangeFn<ColumnSort[]>;
}

interface ResizeConfig {
  enabled: boolean;
  columnSizing?: ColumnSizingState;
  onColumnResize?: OnChangeFn<ColumnSizingState>;
}

interface SelectionConfig {
  rowSelection?: RowSelectionState;
  setRowSelection?: OnChangeFn<RowSelectionState>;
}

export interface PinningConfig {
  rowPinning: RowPinningState;
  setRowPinning: OnChangeFn<RowPinningState>;
}

interface GroupingConfig {
  groupedColumnMode: false | "reorder" | "remove";
  grouping: GroupingState;
  setGrouping?: OnChangeFn<GroupingState>;
}

interface ExpandingConfig {
  autoResetExpanded: boolean;
  expanded: ExpandedState;
  setExpanded: OnChangeFn<ExpandedState>;
}

interface DataTableProps<TData, TValue> {
  columns: ColumnDef<TData, TValue>[];
  columnsStatistic?: ColumnsStatistic;
  aggregationMap?: Record<string, unknown>;
  data: TData[];
  onRowClick?: (row: TData) => void;
  renderCustomRow?: (row: Row<TData>) => ReactNode | null;
  getIsCustomRow?: (row: Row<TData>) => boolean;
  activeRowId?: string;
  getRowClassName?: (row: Row<TData>) => string;
  sortConfig?: SortConfig;
  resizeConfig?: ResizeConfig;
  selectionConfig?: SelectionConfig;
  pinningConfig?: PinningConfig;
  groupingConfig?: GroupingConfig;
  expandingConfig?: ExpandingConfig;
  getRowId?: (row: TData) => string;
  getSubRows?: (originalRow: TData, index: number) => TData[] | undefined;
  getRowHeightStyle?: (height: ROW_HEIGHT) => React.CSSProperties;
  rowHeight?: ROW_HEIGHT;
  columnPinning?: ColumnPinningState;
  columnPinningState?: ColumnPinningState;
  noData?: ReactNode;
  autoWidth?: boolean;
  stickyHeader?: boolean;
  TableWrapper?: React.FC<DataTableWrapperProps>;
  TableBody?: React.FC<DataTableBodyProps<TData>>;
  columnVirtualization?: ColumnVirtualizationConfig;
  rowVirtualization?: RowVirtualizationConfig;
  meta?: Omit<
    TableMeta<TData>,
    "columnsStatistic" | "rowHeight" | "rowHeightStyle"
  >;
  showLoadingOverlay?: boolean;
  showSkeleton?: boolean;
}

const DataTable = <TData, TValue>({
  columns,
  columnsStatistic,
  aggregationMap,
  data,
  onRowClick,
  renderCustomRow,
  getIsCustomRow = () => false,
  activeRowId,
  getRowClassName,
  sortConfig,
  resizeConfig,
  selectionConfig,
  pinningConfig,
  groupingConfig,
  expandingConfig,
  getRowId,
  getRowHeightStyle = calculateHeightStyle,
  rowHeight = ROW_HEIGHT.small,
  columnPinning,
  columnPinningState,
  noData,
  autoWidth = false,
  TableWrapper = DataTableWrapper,
  TableBody = DataTableBody,
  columnVirtualization,
  rowVirtualization,
  stickyHeader = false,
  meta,
  getSubRows,
  showLoadingOverlay = false,
  showSkeleton = false,
}: DataTableProps<TData, TValue>) => {
  const isResizable = resizeConfig && resizeConfig.enabled;
  const isRowClickable = isFunction(onRowClick);

  // Overlay columns (row actions) must be the rightmost pinned columns: they
  // take no width, and the gutter they reserve belongs to the column before.
  const overlayColumnIds = useMemo(
    () =>
      columns
        .filter((c) => c.meta?.overlay)
        .map((c) => c.id ?? (c as { accessorKey?: string }).accessorKey)
        .filter((id): id is string => Boolean(id)),
    [columns],
  );
  const overlayColumnPinning = useMemo(() => {
    if (!overlayColumnIds.length) return undefined;
    const pinning = columnPinningState ?? columnPinning;
    return {
      left: pinning?.left ?? [],
      right: [
        ...(pinning?.right ?? []).filter(
          (id) => !overlayColumnIds.includes(id),
        ),
        ...overlayColumnIds,
      ],
    };
  }, [overlayColumnIds, columnPinningState, columnPinning]);

  const table = useReactTable({
    data,
    columns,
    getRowId,
    getSubRows,
    columnResizeMode: "onChange",
    ...(isBoolean(groupingConfig?.groupedColumnMode) ||
    groupingConfig?.groupedColumnMode
      ? {
          groupedColumnMode: groupingConfig!.groupedColumnMode,
        }
      : {}),
    ...(isBoolean(expandingConfig?.autoResetExpanded)
      ? {
          autoResetExpanded: expandingConfig!.autoResetExpanded,
        }
      : {}),
    enableSorting: sortConfig?.enabled ?? false,
    keepPinnedRows: false,
    enableMultiSort: sortConfig?.enabledMultiSorting ?? false,
    enableSortingRemoval: false,
    onSortingChange: sortConfig?.setSorting,
    getCoreRowModel: getCoreRowModel(),
    getExpandedRowModel: getExpandedRowModel(),
    getGroupedRowModel: getGroupedRowModel(),
    onRowSelectionChange: selectionConfig?.setRowSelection,
    onRowPinningChange: pinningConfig?.setRowPinning,
    onGroupingChange: groupingConfig?.setGrouping,
    onExpandedChange: expandingConfig?.setExpanded,
    onColumnSizingChange: resizeConfig?.onColumnResize,
    state: {
      ...(sortConfig?.sorting && { sorting: sortConfig.sorting }),
      ...(selectionConfig?.rowSelection && {
        rowSelection: selectionConfig.rowSelection,
      }),
      ...(pinningConfig?.rowPinning && {
        rowPinning: pinningConfig.rowPinning,
      }),
      ...(groupingConfig?.grouping && { grouping: groupingConfig.grouping }),
      ...(expandingConfig?.expanded && { expanded: expandingConfig.expanded }),
      ...(resizeConfig?.columnSizing && {
        columnSizing: resizeConfig.columnSizing,
      }),
      ...(columnPinningState && { columnPinning: columnPinningState }),
      ...(overlayColumnPinning && { columnPinning: overlayColumnPinning }),
    },
    initialState: {
      ...(columnPinning && { columnPinning }),
    },
    meta: {
      columnsStatistic,
      rowHeight,
      rowHeightStyle: getRowHeightStyle(rowHeight),
      aggregationMap,
      ...meta,
    },
  });

  const rowClickWrapper = useCustomRowClick();
  const { lastLeftPinnedColumnId, lastRightPinnedColumnId } =
    computePinnedColumnIds(table);
  const columnSizing = table.getState().columnSizing;
  const headers = table.getFlatHeaders();

  const resizableHeaders = useMemo(() => {
    if (!isResizable) return undefined;
    const map = new Map<string, (typeof headers)[number]>();
    headers.forEach((header) => {
      if (getCanResizeHeader(header)) map.set(header.column.id, header);
    });
    return map;
  }, [headers, isResizable]);

  const renderCellResizer = (cell: Cell<TData, unknown>) => {
    const header = resizableHeaders?.get(cell.column.id);
    return header ? <DataTableCellResizer header={header} /> : null;
  };

  const cols = useMemo(() => {
    const retVal: { id: string; size: number; overlay?: boolean }[] = [];
    headers.forEach((header) => {
      const index = header.column.getIndex();
      if (index !== -1) {
        retVal[index] = {
          id: header.column.id,
          size: header.column.getSize(),
          overlay: header.column.columnDef.meta?.overlay,
        };
      }
    });
    return retVal;
    // we need columnSizing here to rebuild the cols array
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [headers, columnSizing]);

  const columnWindow = useColumnVirtualization(table, columnVirtualization, {
    supported: !isFunction(renderCustomRow),
  });

  // An overlay column (row actions) renders 0px wide; its size is a gutter
  // added to the last data column instead, so that column's resize handle
  // stays at the very end of the table.
  const { colWidths, gutter } = useMemo(() => {
    const overlay = cols.find((c) => c?.overlay);
    if (!overlay) {
      return {
        colWidths: getColumnWidths(cols, columnWindow, FIXED_WIDTH_COLUMN_IDS),
        gutter: 0,
      };
    }

    const lastDataId = cols.filter((c) => c && c.id !== overlay.id).at(-1)?.id;
    const sizedCols = cols.map((c) =>
      c?.id === overlay.id
        ? { ...c, size: 0 }
        : c?.id === lastDataId
          ? { ...c, size: c.size + overlay.size }
          : c,
    );
    const fixedIds = new Set([...FIXED_WIDTH_COLUMN_IDS, overlay.id]);
    if (lastDataId) fixedIds.delete(lastDataId);

    return {
      colWidths: getColumnWidths(sizedCols, columnWindow, fixedIds),
      gutter: overlay.size,
    };
  }, [cols, columnWindow]);

  const [tableHeight, setTableHeight] = useState(0);
  const [hasHorizontalScroll, setHasHorizontalScroll] = useState(false);
  const { ref: tableRef } = useObserveResizeNode<HTMLTableElement>((node) => {
    setTableHeight(node.clientHeight);
    setHasHorizontalScroll(
      node.parentElement!.scrollWidth > node?.parentElement!.clientWidth,
    );
  });

  // TODO move this workaround to context that wil be added to handle columns width
  // In the version of Chrome Version 134.0.6998.89 (Official Build) (arm64)
  // was introduced an issue that border (from row) for sticky cells is not presented on some displays
  // this workaround checks if table can be scrolled and only then allow the library to set position sticky for cells
  const stickyBorderWorkaround = !hasHorizontalScroll && !stickyHeader;

  const renderRow = (row: Row<TData>) => {
    if (isFunction(renderCustomRow) && getIsCustomRow(row)) {
      return renderCustomRow(row);
    }

    const cells = row.getVisibleCells().slice();
    const isGrouped = row.getIsGrouped();

    if (isGrouped) {
      cells.sort(
        (c1, c2) => Number(c2.getIsGrouped()) - Number(c1.getIsGrouped()),
      );
    }

    return (
      <TableRow
        key={row.id}
        data-state={row.getIsSelected() && "selected"}
        data-row-active={row.id === activeRowId}
        data-row-id={row.id}
        className={cn(
          {
            "cursor-pointer": isRowClickable || isGrouped,
          },
          getRowClassName?.(row),
        )}
        {...(isRowClickable || isGrouped
          ? {
              onClick: (e) =>
                // A click inside a dialog or menu a cell opened reaches the row through React, not the page.
                e.currentTarget.contains(e.target as Node) &&
                rowClickWrapper(
                  e,
                  isGrouped
                    ? () => {
                        row.toggleExpanded();
                      }
                    : () => {
                        onRowClick?.(row.original);
                      },
                ),
            }
          : {})}
      >
        {sliceColumnWindow(cells, columnWindow).map((cell) =>
          isColumnSpacer(cell) ? (
            <ColumnSpacerCell key={cell.id} spacer={cell} />
          ) : (
            renderCell(row, cell)
          ),
        )}
      </TableRow>
    );
  };

  const renderCell = (row: Row<TData>, cell: Cell<TData, unknown>) => {
    const pinningStyles = getCommonPinningStyles({
      column: cell.column,
      applyStickyWorkaround: stickyBorderWorkaround,
      lastRightPinnedColumnId,
    });

    if (cell.getIsGrouped()) {
      return (
        <TableCell
          key={cell.id}
          data-cell-id={cell.id}
          style={getCommonPinningStyles({
            column: cell.column,
            applyStickyWorkaround: stickyBorderWorkaround,
            forceGroup: true,
            lastRightPinnedColumnId,
          })}
          className={getCommonPinningClasses({
            column: cell.column,
            forceGroup: true,
            lastLeftPinnedColumnId,
          })}
        >
          {flexRender(cell.column.columnDef.cell, cell.getContext())}
        </TableCell>
      );
    }

    if (cell.getIsAggregated()) {
      if (aggregationMap) {
        // The overlay cell keeps its class so the last data column still
        // reserves the row-actions gutter on group rows.
        const isOverlay = cell.column.columnDef.meta?.overlay;
        return (
          <TableCell
            key={cell.id}
            data-cell-id={cell.id}
            {...(isOverlay && {
              style: pinningStyles,
              className: getCommonPinningClasses({
                column: cell.column,
                lastLeftPinnedColumnId,
              }),
            })}
          >
            {flexRender(
              cell.column.columnDef.aggregatedCell,
              cell.getContext(),
            )}
          </TableCell>
        );
      }

      if (!getSubRows) {
        return null;
      }
    }

    if (cell.getIsPlaceholder()) {
      return (
        <TableCell
          key={cell.id}
          data-cell-id={cell.id}
          style={pinningStyles}
          className={getCommonPinningClasses({
            column: cell.column,
            lastLeftPinnedColumnId,
          })}
        >
          {renderCellResizer(cell)}
        </TableCell>
      );
    }

    return (
      <TableCell
        key={cell.id}
        data-cell-id={cell.id}
        style={pinningStyles}
        className={getCommonPinningClasses({
          column: cell.column,
          lastLeftPinnedColumnId,
        })}
        // Row actions open dialogs and popovers in portals, whose clicks still
        // bubble through the React tree to the row; keep them from opening it.
        {...(cell.column.columnDef.meta?.overlay && {
          onClick: (e: React.MouseEvent) => e.stopPropagation(),
        })}
      >
        {flexRender(cell.column.columnDef.cell, cell.getContext())}
        {renderCellResizer(cell)}
      </TableCell>
    );
  };

  const renderNoData = () => {
    return (
      <TableRow data-testid="no-data-row">
        <TableCell colSpan={table.getAllLeafColumns().length || 1}>
          {noData ? (
            noData
          ) : (
            <div className="flex h-28 items-center justify-center text-muted-slate">
              No results
            </div>
          )}
        </TableCell>
      </TableRow>
    );
  };

  return (
    <div className={cn(showSkeleton && "mask-fade-to-bottom")}>
      <TableWrapper>
        <DataTableTooltipContext>
          <Table
            ref={tableRef}
            className="comet-cell-borders"
            style={{
              ...(!autoWidth && { minWidth: table.getTotalSize() }),
              ...(tableHeight && { "--data-table-height": `${tableHeight}px` }),
              ...(gutter && { "--row-actions-gutter": `${gutter}px` }),
            }}
          >
            <colgroup>
              {sliceColumnWindow(cols, columnWindow).map((i) => (
                <col key={i.id} style={{ width: colWidths[i.id] }} />
              ))}
            </colgroup>
            <TableHeader
              className={cn(stickyHeader && "sticky z-10")}
              {...(stickyHeader && {
                [STICKY_ATTRIBUTE_VERTICAL]: STICKY_DIRECTION.vertical,
              })}
            >
              {table.getHeaderGroups().map((headerGroup, index, groups) => {
                const isLastRow = index === groups.length - 1;

                return (
                  <TableRow
                    key={headerGroup.id}
                    className={cn(
                      "bg-soft-background",
                      !isLastRow && "!border-b-0",
                    )}
                  >
                    {sliceColumnWindowHeaders(
                      headerGroup.headers,
                      columnWindow,
                    ).map((entry) => {
                      if (isColumnSpacer(entry)) {
                        return (
                          <ColumnSpacerCell
                            key={entry.id}
                            spacer={entry}
                            isHeader
                          />
                        );
                      }

                      const { header, colSpan, key } = entry;

                      return (
                        <TableHead
                          key={key ?? header.id}
                          data-header-id={header.id}
                          style={{
                            zIndex: TABLE_HEADER_Z_INDEX + (isLastRow ? 0 : 1),
                            ...getCommonPinningStyles({
                              column: header.column,
                              isHeader: true,
                              isLastHeaderRow: isLastRow,
                              lastRightPinnedColumnId,
                            }),
                          }}
                          className={getCommonPinningClasses({
                            column: header.column,
                            isHeader: true,
                            lastLeftPinnedColumnId,
                          })}
                          colSpan={colSpan}
                        >
                          {header.isPlaceholder
                            ? ""
                            : flexRender(
                                header.column.columnDef.header,
                                header.getContext(),
                              )}
                          {isResizable ? (
                            <DataTableColumnResizer header={header} />
                          ) : null}
                        </TableHead>
                      );
                    })}
                  </TableRow>
                );
              })}
            </TableHeader>
            {showSkeleton ? (
              <DataTableSkeletonBody
                table={table}
                columnWindow={columnWindow}
              />
            ) : (
              <TableBody
                table={table}
                renderRow={renderRow}
                renderNoData={renderNoData}
                showLoadingOverlay={showLoadingOverlay}
                rowVirtualization={rowVirtualization}
              />
            )}
          </Table>
        </DataTableTooltipContext>
      </TableWrapper>
    </div>
  );
};

export default DataTable;
