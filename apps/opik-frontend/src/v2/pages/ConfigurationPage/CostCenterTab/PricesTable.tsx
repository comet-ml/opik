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
import ColoredTag from "@/shared/ColoredTag/ColoredTag";
import { getCellTagSize, TAG_SIZE_MAP } from "@/constants/shared";
import TextCell from "@/shared/DataTableCells/TextCell";
import TimeCell from "@/shared/DataTableCells/TimeCell";
import {
  generateActionsColumDef,
  generatePinColumDef,
} from "@/shared/DataTable/utils";
import PriceRowActionsCell, { PriceRowActions } from "./PriceRowActionsCell";
import { convertColumnDataToColumn } from "@/lib/table";
import { cn } from "@/lib/utils";
import { COLUMN_PIN_ID, COLUMN_TYPE, ColumnData } from "@/types/shared";
import {
  ANY_PROVIDER_LABEL,
  CACHE_FIELDS,
  catalogTypeLabel,
  CatalogEntry,
  ModelPriceFieldDef,
  PRICE_FIELDS,
  PRICE_LABELS,
  PriceField,
  describeAliasTarget,
  fieldByKey,
} from "@/lib/model-prices";
import {
  PRICE_UNIT_SUFFIX,
  formatPrice,
  typeTagVariantOf,
} from "@/shared/CostBreakdown/format";
import { typeDescriptionOf } from "./format";

const NO_VALUE = "-";
const ICON_COLUMN_SIZE = 32;

const TypeCell = (context: CellContext<CatalogEntry, unknown>) => {
  const entry = context.row.original;
  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      <ColoredTag
        label={catalogTypeLabel(entry.type)}
        variant={typeTagVariantOf(entry.type)}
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

export const MORE_COLUMN_ID = "more";

type MoreMeta = {
  fields: Map<string, ModelPriceFieldDef>;
  onOpen?: (entry: CatalogEntry) => void;
};

// Every price besides input and output: the cache prices, then each custom rate by its field's name.
export const morePricesOf = (
  entry: CatalogEntry,
  fields: Map<string, ModelPriceFieldDef>,
) => {
  if (entry.row?.kind === "alias") return [];
  return [
    ...CACHE_FIELDS.filter((field) => entry.prices[field]).map(
      (field) => PRICE_LABELS[field],
    ),
    ...(entry.row?.custom_rates ?? []).map(
      (rate) => fields.get(rate.field_key)?.label ?? rate.field_key,
    ),
  ];
};

const describeMore = (count: number) =>
  `+${count} ${count === 1 ? "field" : "fields"}`;

const MoreCell = (context: CellContext<CatalogEntry, unknown>) => {
  const { fields, onOpen } = (context.column.columnDef.meta?.custom ??
    {}) as Partial<MoreMeta>;
  const entry = context.row.original;
  const labels = morePricesOf(entry, fields ?? new Map());
  return (
    <CellWrapper
      metadata={context.column.columnDef.meta}
      tableMetadata={context.table.options.meta}
    >
      {labels.length ? (
        <TooltipWrapper
          content={
            <span className="flex flex-col gap-0.5">
              {labels.map((label, i) => (
                <span key={i}>{label}</span>
              ))}
            </span>
          }
        >
          <button
            type="button"
            className="min-w-0 max-w-full truncate text-left hover:underline"
            aria-label={`${labels.length} more ${
              labels.length === 1 ? "price" : "prices"
            } for ${entry.model}: ${labels.join(", ")}`}
            onClick={(event) => {
              event.stopPropagation();
              onOpen?.(entry);
            }}
          >
            {describeMore(labels.length)}
          </button>
        </TooltipWrapper>
      ) : (
        <span>{NO_VALUE}</span>
      )}
    </CellWrapper>
  );
};

const moreColumn = (meta: MoreMeta): ColumnData<CatalogEntry> => ({
  id: MORE_COLUMN_ID,
  label: "More",
  type: COLUMN_TYPE.string,
  accessorFn: (entry) =>
    morePricesOf(entry, meta.fields).join(", ") || NO_VALUE,
  cell: MoreCell as never,
  customMeta: meta,
  size: 110,
});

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
    label: "Type",
    type: COLUMN_TYPE.category,
    accessorFn: (entry) => catalogTypeLabel(entry.type),
    cell: TypeCell as never,
    size: 100,
  },
  ...PRICE_FIELDS.map((field) => ({
    id: field,
    label: `${PRICE_LABELS[field]} ${PRICE_UNIT_SUFFIX}`,
    type: COLUMN_TYPE.cost,
    cell: PriceCell as never,
    size: 140,
  })),
  moreColumn({ fields: new Map() }),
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

export const DEFAULT_SELECTED_COLUMNS = [
  "provider",
  "type",
  "input_price",
  "output_price",
  MORE_COLUMN_ID,
  "last_updated_at",
];

export const DEFAULT_COLUMNS_ORDER = PRICE_COLUMNS.map((column) => column.id);

const COLUMN_PINNING: ColumnPinningState = {
  left: [COLUMN_PIN_ID, "model"],
  right: [],
};

type PricesTableProps = {
  entries: CatalogEntry[];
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
  fields: ModelPriceFieldDef[];
};

const PricesTable: React.FC<PricesTableProps> = ({
  entries,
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
  fields,
}) => {
  const columns = useMemo<ColumnDef<CatalogEntry>[]>(
    () => [
      // DataTable stretches every column to fill the row, so the icon-only
      // pin and actions columns start smaller to end up near 40 px.
      { ...generatePinColumDef<CatalogEntry>(), size: ICON_COLUMN_SIZE },
      ...convertColumnDataToColumn<CatalogEntry, CatalogEntry>([MODEL_COLUMN], {
        sortableColumns: ["model"],
      }),
      ...convertColumnDataToColumn<CatalogEntry, CatalogEntry>(
        PRICE_COLUMNS.map((column) =>
          column.id === MORE_COLUMN_ID
            ? moreColumn({ fields: fieldByKey(fields), onOpen })
            : column,
        ),
        { selectedColumns, columnsOrder },
      ),
      ...(canEdit
        ? [
            {
              ...generateActionsColumDef<CatalogEntry>({
                cell: PriceRowActionsCell as never,
                customMeta: { onRemove } satisfies PriceRowActions,
              }),
              size: ICON_COLUMN_SIZE,
            },
          ]
        : []),
    ],
    [selectedColumns, columnsOrder, canEdit, onRemove, fields, onOpen],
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
