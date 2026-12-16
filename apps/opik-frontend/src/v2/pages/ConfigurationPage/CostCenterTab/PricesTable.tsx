import React, { useMemo } from "react";
import { Link2 } from "lucide-react";
import {
  CellContext,
  ColumnDef,
  ColumnPinningState,
  ColumnSizingState,
  ColumnSort,
  OnChangeFn,
  RowPinningState,
  functionalUpdate,
} from "@tanstack/react-table";
import DataTable from "@/shared/DataTable/DataTable";
import DataTableNoMatchingData from "@/shared/DataTableNoData/DataTableNoMatchingData";
import CellWrapper from "@/shared/DataTableCells/CellWrapper";
import CellTooltipWrapper from "@/shared/DataTableCells/CellTooltipWrapper";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { getCellTagSize, TAG_SIZE_MAP } from "@/constants/shared";
import TextCell from "@/shared/DataTableCells/TextCell";
import TimeCell from "@/shared/DataTableCells/TimeCell";
import {
  generateActionsColumDef,
  generatePinColumDef,
} from "@/shared/DataTable/utils";
import PriceRowActionsCell, { PriceRowActions } from "./PriceRowActionsCell";
import PriceFromTag from "@/shared/CostBreakdown/PriceFromTag";
import PriceFromHeader from "./PriceFromHeader";
import { convertColumnDataToColumn } from "@/lib/table";
import { cn } from "@/lib/utils";
import { COLUMN_PIN_ID, COLUMN_TYPE, ColumnData } from "@/types/shared";
import {
  ANY_PROVIDER_LABEL,
  AppliedRate,
  CatalogEntry,
  ModelPriceFieldDef,
  PRICE_FIELDS,
  PRICE_LABELS,
  PriceField,
  SORTABLE_PRICE_COLUMNS,
  describeAliasTarget,
  describeRatePer,
  priceFromTypeOf,
} from "@/lib/model-prices";
import {
  PRICE_UNIT_SUFFIX,
  formatExactPrice,
  formatPrice,
} from "@/shared/CostBreakdown/format";
import { priceFromLabelOf, typeDescriptionOf } from "./format";

const NO_VALUE = "-";
const ICON_COLUMN_SIZE = 32;

const TypeCell = (context: CellContext<CatalogEntry, unknown>) => {
  const entry = context.row.original;
  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      <PriceFromTag
        type={priceFromTypeOf(entry)}
        label={priceFromLabelOf(entry)}
        tooltip={typeDescriptionOf(entry)}
        size={getCellTagSize(context, TAG_SIZE_MAP)}
      />
    </CellWrapper>
  );
};

const PriceCell = (context: CellContext<CatalogEntry, unknown>) => {
  const entry = context.row.original;
  const field = context.column.id as PriceField;

  if (entry.row?.kind === "alias") {
    const aliasPrice = formatPrice(entry.aliasPrices?.[field]);
    return (
      <CellWrapper
        metadata={context.column.columnDef.meta}
        tableMetadata={context.table.options.meta}
      >
        <TooltipWrapper
          content={`Priced like ${describeAliasTarget(entry.row)}`}
        >
          <span className="flex min-w-0 items-center gap-1 text-muted-slate">
            {aliasPrice && <Link2 className="size-3 shrink-0" />}
            <span className="truncate">{aliasPrice ?? NO_VALUE}</span>
          </span>
        </TooltipWrapper>
      </CellWrapper>
    );
  }

  if (entry.billedPer) {
    return (
      <CellWrapper
        metadata={context.column.columnDef.meta}
        tableMetadata={context.table.options.meta}
      >
        <TooltipWrapper
          content={`Priced per ${entry.billedPer}, not per token`}
        >
          <span className="truncate text-muted-slate">{NO_VALUE}</span>
        </TooltipWrapper>
      </CellWrapper>
    );
  }

  const text = formatPrice(entry.prices[field]) ?? NO_VALUE;
  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      <CellTooltipWrapper content={text}>
        <span className="truncate">{text}</span>
      </CellTooltipWrapper>
    </CellWrapper>
  );
};

type RateColumnMeta = {
  fieldKey: string;
  rateOf: (entry: CatalogEntry, fieldKey: string) => AppliedRate | undefined;
};

const RateCell = (context: CellContext<CatalogEntry, unknown>) => {
  const { fieldKey, rateOf } = (context.column.columnDef.meta?.custom ??
    {}) as Partial<RateColumnMeta>;
  const entry = context.row.original;
  const applied = fieldKey ? rateOf?.(entry, fieldKey) : undefined;
  const text = applied ? formatExactPrice(applied.rate) : NO_VALUE;

  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      {applied?.viaAlias && entry.row ? (
        <TooltipWrapper
          content={`Priced like ${describeAliasTarget(entry.row)}`}
        >
          <span className="flex min-w-0 items-center gap-1 text-muted-slate">
            <Link2 className="size-3 shrink-0" />
            <span className="truncate">{text}</span>
          </span>
        </TooltipWrapper>
      ) : (
        <CellTooltipWrapper content={text}>
          <span className="truncate">{text}</span>
        </CellTooltipWrapper>
      )}
    </CellWrapper>
  );
};

const NoteCell = (context: CellContext<CatalogEntry, unknown>) => {
  const note = context.getValue<string | undefined>();
  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      <TooltipWrapper content={note}>
        <span className="truncate">{note || NO_VALUE}</span>
      </TooltipWrapper>
    </CellWrapper>
  );
};

const MODEL_COLUMN: ColumnData<CatalogEntry> = {
  id: "model",
  label: "Model",
  type: COLUMN_TYPE.string,
  cell: TextCell as never,
  size: 240,
};

export const PRICE_COLUMNS: ColumnData<CatalogEntry>[] = [
  {
    id: "provider",
    label: "Provider",
    type: COLUMN_TYPE.string,
    accessorFn: (entry) => entry.provider || ANY_PROVIDER_LABEL,
    cell: TextCell as never,
    size: 140,
  },
  {
    id: "type",
    label: "Price from",
    header: PriceFromHeader as never,
    type: COLUMN_TYPE.category,
    accessorFn: (entry) => priceFromLabelOf(entry),
    cell: TypeCell as never,
    size: 170,
  },
  ...PRICE_FIELDS.map((field) => ({
    id: field,
    label: `${PRICE_LABELS[field]} ${PRICE_UNIT_SUFFIX}`,
    type: COLUMN_TYPE.cost,
    cell: PriceCell as never,
    size: 140,
  })),
  {
    id: "last_updated_at",
    label: "Last updated",
    type: COLUMN_TYPE.time,
    accessorFn: (entry) => entry.lastUpdatedAt,
    cell: TimeCell as never,
    size: 130,
  },
  {
    id: "note",
    label: "Note",
    type: COLUMN_TYPE.string,
    accessorFn: (entry) => entry.row?.note ?? undefined,
    cell: NoteCell as never,
    size: 200,
  },
];

export const fieldColumnId = (fieldKey: string) => `field:${fieldKey}`;

export const withFieldColumns = (
  fields: ModelPriceFieldDef[],
  rateOf: RateColumnMeta["rateOf"],
): ColumnData<CatalogEntry>[] => {
  const fieldColumns = fields.map((field): ColumnData<CatalogEntry> => ({
    id: fieldColumnId(field.field_key),
    label: `${field.label} /${describeRatePer(field.rate_per, field.unit)}`,
    type: COLUMN_TYPE.cost,
    accessorFn: (entry) => rateOf(entry, field.field_key)?.rate,
    cell: RateCell as never,
    customMeta: { fieldKey: field.field_key, rateOf },
    size: 160,
  }));
  const at = PRICE_COLUMNS.findIndex(({ id }) => id === "cache_write_price");
  return [
    ...PRICE_COLUMNS.slice(0, at + 1),
    ...fieldColumns,
    ...PRICE_COLUMNS.slice(at + 1),
  ];
};

// A saved order predates the fields added since, which would otherwise land after Last updated and Note.
export const withFieldColumnsOrder = (
  order: string[],
  columns: ColumnData<CatalogEntry>[],
) => {
  const missing = columns
    .map(({ id }) => id)
    .filter((id) => id.startsWith("field:") && !order.includes(id));
  if (!missing.length) return order;
  const at = order.indexOf("cache_write_price") + 1;
  return at > 0
    ? [...order.slice(0, at), ...missing, ...order.slice(at)]
    : [...order, ...missing];
};

export const DEFAULT_SELECTED_COLUMNS = [
  "provider",
  "type",
  "input_price",
  "output_price",
  "last_updated_at",
];

export const DEFAULT_COLUMNS_ORDER = PRICE_COLUMNS.map((column) => column.id);

const COLUMN_PINNING: ColumnPinningState = {
  left: [COLUMN_PIN_ID, "model"],
  right: [],
};

type PricesTableProps = {
  entries: CatalogEntry[];
  priceColumns: ColumnData<CatalogEntry>[];
  selectedColumns: string[];
  columnsOrder: string[];
  columnsWidth: ColumnSizingState;
  onColumnsWidthChange: OnChangeFn<ColumnSizingState>;
  sorting: ColumnSort[];
  onSortingChange: OnChangeFn<ColumnSort[]>;
  pinnedKeys: string[];
  onPinnedKeysChange: (keys: string[]) => void;
  activeKey?: string;
  onOpen: (entry: CatalogEntry) => void;
  onClearFilters: () => void;
  canEdit: boolean;
  onRemove: (entry: CatalogEntry) => void;
  customRatesEnabled: boolean;
};

const PricesTable: React.FC<PricesTableProps> = ({
  entries,
  priceColumns,
  selectedColumns,
  columnsOrder,
  columnsWidth,
  onColumnsWidthChange,
  sorting,
  onSortingChange,
  pinnedKeys,
  onPinnedKeysChange,
  activeKey,
  onOpen,
  onClearFilters,
  canEdit,
  onRemove,
  customRatesEnabled,
}) => {
  const columns = useMemo<ColumnDef<CatalogEntry>[]>(
    () => [
      // DataTable stretches every column to fill the row, so the icon-only
      // pin and actions columns start smaller to end up near 40 px.
      { ...generatePinColumDef<CatalogEntry>(), size: ICON_COLUMN_SIZE },
      ...convertColumnDataToColumn<CatalogEntry, CatalogEntry>([MODEL_COLUMN], {
        sortableColumns: ["model"],
      }),
      // TanStack starts a column high to low unless its first row's value is text, and these columns read no value
      // (the list comes sorted), so a price would sort from the most expensive first.
      ...convertColumnDataToColumn<CatalogEntry, CatalogEntry>(priceColumns, {
        selectedColumns,
        columnsOrder,
        sortableColumns: SORTABLE_PRICE_COLUMNS,
      }).map((column) => ({ ...column, sortDescFirst: false })),
      ...(canEdit
        ? [
            {
              ...generateActionsColumDef<CatalogEntry>({
                cell: PriceRowActionsCell as never,
                customMeta: {
                  onRemove,
                  customRatesEnabled,
                } satisfies PriceRowActions,
              }),
              size: ICON_COLUMN_SIZE,
            },
          ]
        : []),
    ],
    [
      priceColumns,
      selectedColumns,
      columnsOrder,
      canEdit,
      onRemove,
      customRatesEnabled,
    ],
  );

  const rowPinning = useMemo<RowPinningState>(
    () => ({ top: pinnedKeys, bottom: [] }),
    [pinnedKeys],
  );
  const setRowPinning: OnChangeFn<RowPinningState> = (updater) =>
    onPinnedKeysChange(functionalUpdate(updater, rowPinning).top ?? []);

  return (
    <div
      className={cn(
        // The table keeps a gutter in its first and last cells; the icon-only
        // pin and actions columns drop it so their icons sit mid-cell.
        "[&_td:first-child_[data-cell-wrapper=true]]:!pl-0",
        canEdit && "[&_td:last-child_[data-cell-wrapper=true]]:!pr-0",
      )}
    >
      <DataTable
        columns={columns}
        data={entries}
        getRowId={(entry) => entry.key}
        onRowClick={onOpen}
        activeRowId={activeKey}
        sortConfig={{ enabled: true, sorting, setSorting: onSortingChange }}
        resizeConfig={{
          enabled: true,
          columnSizing: columnsWidth,
          onColumnResize: onColumnsWidthChange,
        }}
        pinningConfig={{ rowPinning, setRowPinning }}
        columnPinning={COLUMN_PINNING}
        noData={<DataTableNoMatchingData onClearFilters={onClearFilters} />}
      />
    </div>
  );
};

export default PricesTable;
