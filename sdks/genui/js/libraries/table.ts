import {
  createTable,
  getCoreRowModel,
  getFilteredRowModel,
  getPaginationRowModel,
  getSortedRowModel,
  type ColumnDef,
  type SortingState,
  type TableState,
} from "@tanstack/table-core";
import { MAX_VIEW_STATE_KEY_LENGTH, type ViewStateApi } from "../src/view";

type Row = Record<string, unknown>;
type ColumnType =
  | "string"
  | "number"
  | "duration"
  | "cost"
  | "boolean"
  | "datetime"
  | "json";

interface Column {
  key: string;
  label?: string;
  type?: ColumnType;
  align?: "left" | "right" | "center";
  width?: number;
  sortable?: boolean;
  format?: (value: unknown, row: Row) => string | Node;
}

type ResolvedColumn = Column &
  Required<Pick<Column, "label" | "type" | "align">>;

interface Options {
  rows: Row[];
  columns?: Column[];
  search?: boolean;
  pageSize?: number;
  pageSizeMenu?: boolean;
  sort?: { key: string; desc?: boolean };
  maxHeight?: number | string;
  empty?: string;
  stateKey?: string;
}

type Widths = Record<string, number>;

interface SavedTable {
  sorting?: SortingState;
  widths?: Widths;
  pageSize?: number;
}

interface Session {
  state: TableState;
  widths: Widths;
  restored: boolean;
}

const STYLE_ID = "ov-table-style";
const EMPTY_VALUE = "-";
const TYPE_SAMPLE = 50;
const DEFAULT_PAGE_SIZE = 100;
const PAGE_SIZES = [5, 10, 25, 50, 100];
const MIN_WIDTH = 80;
const MIN_SCROLL_HEIGHT = 130;
const CELL_PADDING = 25;
const EDGE_PADDING = 8;
const SORT_ICON_WIDTH = 18;
const NUMERIC_TYPES = new Set<ColumnType>(["number", "duration", "cost"]);

const ROW_HOVER =
  "color-mix(in srgb, var(--ov-action-primary) 7%, var(--ov-background-primary))";

const CSS = `
.ov-table{display:flex;flex-direction:column;gap:var(--ov-spacing-12);min-width:0;height:100%;font:var(--ov-type-body-small);color:var(--ov-text-primary)}
.ov-table-search{position:relative;align-self:flex-start;width:200px;max-width:100%}
.ov-table-search svg{position:absolute;top:50%;left:var(--ov-spacing-8);width:12px;height:12px;transform:translateY(-50%);color:var(--ov-icon-secondary);pointer-events:none}
.ov-table-search input{box-sizing:border-box;width:100%;height:24px;padding:4px 28px;font:var(--ov-type-body-small);color:var(--ov-text-primary);background:var(--ov-background-primary);border:1px solid var(--ov-border-default);border-radius:var(--ov-radius-4);outline:none}
.ov-table-search input::-webkit-search-cancel-button{appearance:none}
.ov-table-search input::placeholder{color:var(--ov-text-placeholder)}
.ov-table-search input:focus-visible{border-color:var(--ov-border-focus)}
.ov-table-scroll{flex:0 1 auto;min-height:0;overflow:auto;border:1px solid var(--ov-border-default);border-radius:var(--ov-radius-8)}
.ov-table table{table-layout:fixed;border-collapse:separate;border-spacing:0}
.ov-table th,.ov-table td{box-sizing:border-box;padding:0 var(--ov-spacing-12);text-align:left;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;border-bottom:1px solid var(--ov-border-default)}
.ov-table th:not(:last-child),.ov-table td:not(:last-child){border-right:1px solid var(--ov-border-default)}
.ov-table th:first-child,.ov-table td:first-child{padding-left:20px}
.ov-table th:last-child,.ov-table td:last-child{padding-right:20px}
.ov-table th{position:sticky;top:0;z-index:1;height:32px;font:var(--ov-type-body-small);color:var(--ov-text-secondary);background:var(--ov-background-primary)}
.ov-table td{height:32px}
.ov-table tbody tr:last-child td{border-bottom:0}
.ov-table tbody tr:hover td{background:${ROW_HOVER}}
:root[data-theme=dark] .ov-table tbody tr:hover td{background:var(--ov-background-secondary)}
.ov-table [data-align=right]{text-align:right;font-variant-numeric:tabular-nums}
.ov-table [data-align=center]{text-align:center}
.ov-table td[data-type=json]{font:var(--ov-type-mono-small)}
.ov-table-sort{all:unset;display:inline-flex;vertical-align:middle;align-items:center;gap:var(--ov-spacing-4);max-width:100%;cursor:pointer}
.ov-table [data-align=right] .ov-table-sort{flex-direction:row-reverse}
.ov-table-sort span{overflow:hidden;text-overflow:ellipsis}
.ov-table-sort svg{display:none;flex:none;width:14px;height:14px}
.ov-table-sort:hover svg,.ov-table-sort[data-sorted] svg{display:block}
.ov-table-sort:focus-visible{outline:2px solid var(--ov-border-focus);outline-offset:2px;border-radius:var(--ov-radius-2)}
.ov-table-resize{position:absolute;top:0;right:0;z-index:2;width:6px;height:100%;cursor:col-resize;touch-action:none}
.ov-table-resize:hover::after,.ov-table-resize[data-active]::after{content:"";position:absolute;top:0;right:0;width:2px;height:100%;background:var(--ov-border-focus)}
.ov-table-empty td{height:112px;text-align:center;color:var(--ov-text-secondary)}
.ov-table-footer{display:flex;align-items:center;justify-content:space-between;gap:var(--ov-spacing-8);font:var(--ov-type-caption);color:var(--ov-text-secondary)}
.ov-table-footer[hidden]{display:none}
.ov-table-footer>div{display:flex;align-items:center;gap:var(--ov-spacing-4)}
.ov-table-footer button{display:inline-flex;align-items:center;justify-content:center;box-sizing:border-box;width:24px;height:24px;padding:0;color:var(--ov-icon-primary);background:var(--ov-background-primary);border:1px solid var(--ov-border-default);border-radius:var(--ov-radius-4);cursor:pointer}
.ov-table-footer button:hover:not(:disabled){background:var(--ov-background-primary-hover)}
.ov-table-footer button:disabled{color:var(--ov-text-disabled);cursor:default}
.ov-table-footer button:focus-visible{outline:2px solid var(--ov-border-focus);outline-offset:1px}
.ov-table-footer svg{flex:none;width:14px;height:14px}
.ov-table-size{position:relative}
.ov-table-footer .ov-table-size>button{width:auto;gap:var(--ov-spacing-4);padding:0 var(--ov-spacing-8);font:var(--ov-type-caption);color:var(--ov-text-primary)}
.ov-table-menu{position:absolute;bottom:calc(100% + var(--ov-spacing-4));left:0;z-index:2;box-sizing:border-box;min-width:96px;padding:var(--ov-spacing-4);background:var(--ov-background-primary);border:1px solid var(--ov-border-default);border-radius:var(--ov-radius-4)}
.ov-table-menu[hidden]{display:none}
.ov-table-menu [role=menuitemradio]{position:relative;display:flex;align-items:center;height:28px;padding:0 var(--ov-spacing-8) 0 28px;font:var(--ov-type-body-small);color:var(--ov-text-primary);border-radius:var(--ov-radius-4);cursor:pointer;outline:none}
.ov-table-menu [role=menuitemradio]:hover,.ov-table-menu [role=menuitemradio]:focus{background:var(--ov-background-primary-hover)}
.ov-table-footer .ov-table-menu svg{position:absolute;left:7px;width:14px;height:14px;color:var(--ov-icon-primary)}
`;

const ICONS = {
  sortAsc: ["m3 8 4-4 4 4", "M7 4v16", "M11 12h4", "M11 16h7", "M11 20h10"],
  sortDesc: ["m3 16 4 4 4-4", "M7 20V4", "M11 4h10", "M11 8h7", "M11 12h4"],
  previous: ["m15 18-6-6 6-6"],
  next: ["m9 18 6-6-6-6"],
  search: ["M11 3a8 8 0 1 0 0 16a8 8 0 1 0 0-16", "m21 21-4.3-4.3"],
  chevronDown: ["m6 9 6 6 6-6"],
  check: ["M20 6 9 17l-5-5"],
};

const sessions = new WeakMap<HTMLElement, Session>();
const cleanups = new WeakMap<HTMLElement, () => void>();
declare const opikViewState: ViewStateApi;
const store = opikViewState;

const el = <K extends keyof HTMLElementTagNameMap>(
  tag: K,
  className?: string,
  text?: string,
) => {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
};

const icon = (paths: string[]) => {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("fill", "none");
  svg.setAttribute("stroke", "currentColor");
  svg.setAttribute("stroke-width", "2");
  svg.setAttribute("stroke-linecap", "round");
  svg.setAttribute("stroke-linejoin", "round");
  svg.setAttribute("aria-hidden", "true");
  for (const d of paths) {
    const path = document.createElementNS(ns, "path");
    path.setAttribute("d", d);
    svg.append(path);
  }
  return svg;
};

const NUMERIC = /^-?(0|[1-9]\d*)(\.\d+)?([eE][-+]?\d+)?$/;

const asNumber = (value: unknown): number | undefined => {
  if (typeof value === "number")
    return Number.isFinite(value) ? value : undefined;
  if (typeof value !== "string" || !NUMERIC.test(value)) return undefined;
  const number = Number(value);
  if (!Number.isFinite(number)) return undefined;
  return /[.eE]/.test(value) || Number.isSafeInteger(number)
    ? number
    : undefined;
};

const isNumeric = (value: unknown) => asNumber(value) !== undefined;

const ZONED = /(Z|[+-]\d{2}:?\d{2})$/i;
const NAIVE_DATETIME =
  /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}(?::\d{2})?)(\.\d+)?$/;

const parseDateTime = (value: unknown): number => {
  if (typeof value === "number") return value;
  const text = String(value).trim();
  const naive = ZONED.test(text) ? null : NAIVE_DATETIME.exec(text);
  if (!naive) return Date.parse(text);
  const fraction = naive[3] ? naive[3].slice(0, 4) : "";
  return Date.parse(`${naive[1]}T${naive[2]}${fraction}Z`);
};

const isDateTime = (value: unknown) =>
  typeof value === "string" &&
  /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/.test(value) &&
  !Number.isNaN(parseDateTime(value));

const isEmpty = (value: unknown) => value == null || value === "";

const parseJson = (value: unknown): object | undefined => {
  if (typeof value === "object" && value !== null) return value;
  if (typeof value !== "string" || !/^\s*[[{]/.test(value)) return undefined;
  try {
    const parsed: unknown = JSON.parse(value);
    return typeof parsed === "object" && parsed !== null ? parsed : undefined;
  } catch {
    return undefined;
  }
};

const inferType = (rows: Row[], key: string): ColumnType => {
  const values = rows
    .slice(0, TYPE_SAMPLE)
    .map((row) => row[key])
    .filter((value) => !isEmpty(value));
  if (!values.length) return "string";
  if (values.every(isNumeric)) return "number";
  if (values.every((value) => typeof value === "boolean")) return "boolean";
  if (values.every(isDateTime)) return "datetime";
  if (values.every((value) => parseJson(value) !== undefined)) return "json";
  return "string";
};

const DATE = new Intl.DateTimeFormat("en-GB", {
  day: "numeric",
  month: "short",
  year: "numeric",
});
const TIME = new Intl.DateTimeFormat("en-US", {
  hour: "numeric",
  minute: "2-digit",
});
const NUMBER = new Intl.NumberFormat("en-US", { maximumFractionDigits: 2 });
const SMALL_NUMBER = new Intl.NumberFormat("en-US", {
  maximumSignificantDigits: 3,
});

const formatNumber = (value: number) =>
  value !== 0 && Math.abs(value) < 1
    ? SMALL_NUMBER.format(value)
    : NUMBER.format(value);
const COLLATOR = new Intl.Collator(undefined, {
  numeric: true,
  sensitivity: "base",
});

const formatDuration = (ms: number) => {
  const scale = 10 ** (ms > 100 ? 1 : ms > 10 ? 2 : 3);
  return `${Math.round((ms / 1000) * scale) / scale}s`;
};

const formatCost = (usd: number) => {
  if (usd === 0) return "$0.00";
  if (usd < 0.01) return "<$0.01";
  return `$${Math.floor(Number((usd * 100).toPrecision(12))) / 100}`;
};

const formatValue = (value: unknown, type: ColumnType): string => {
  if (isEmpty(value)) return EMPTY_VALUE;
  const number = asNumber(value);
  if (type === "number" && number !== undefined) return formatNumber(number);
  if ((type === "cost" || type === "duration") && number === undefined)
    return EMPTY_VALUE;
  if (type === "duration" && number !== undefined)
    return formatDuration(number);
  if (type === "cost" && number !== undefined) return formatCost(number);
  if (type === "datetime") {
    const date = new Date(parseDateTime(value));
    return Number.isNaN(date.getTime())
      ? String(value)
      : `${DATE.format(date)}, ${TIME.format(date)}`;
  }
  if (type === "json") {
    const parsed = parseJson(value);
    if (parsed !== undefined)
      return JSON.stringify(parsed, null, 1).replace(/\n\s*/g, " ");
  }
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
};

const sortValue = (value: unknown, type: ColumnType) => {
  if (isEmpty(value)) return undefined;
  if (NUMERIC_TYPES.has(type) && typeof value !== "boolean") {
    const number = asNumber(value);
    if (number !== undefined) return number;
  }
  if (type === "datetime") return parseDateTime(value);
  if (type === "boolean") return value ? 1 : 0;
  return typeof value === "object" ? JSON.stringify(value) : String(value);
};

let canvas: CanvasRenderingContext2D | null | undefined;

const measure = (texts: string[], font: string): number[] => {
  if (canvas === undefined)
    canvas = document.createElement("canvas").getContext("2d");
  const context = canvas;
  if (!context) return texts.map((text) => [...text].length * 7);
  context.font = font;
  return texts.map((text) => context.measureText(text).width);
};

const shareWidth = (widths: Widths, available: number): Widths => {
  let remaining = available;
  let left = Object.keys(widths).length;
  return Object.fromEntries(
    Object.entries(widths)
      .sort(([, a], [, b]) => a - b)
      .map(([id, width]) => {
        const share = Math.floor(remaining / left);
        const shown = Math.min(width, Math.max(MIN_WIDTH, share));
        remaining -= shown;
        left -= 1;
        return [id, shown];
      }),
  );
};

const pathKey = (root: HTMLElement) => {
  const parts: string[] = [];
  for (
    let node: HTMLElement | null = root;
    node && node !== document.body;
    node = node.parentElement
  ) {
    const siblings = node.parentElement
      ? [...node.parentElement.children].filter(
          (child) => child.tagName === node!.tagName,
        )
      : [node];
    parts.unshift(`${node.tagName.toLowerCase()}${siblings.indexOf(node)}`);
  }
  return `table:${parts.join(">")}`;
};

const fitKey = (key: string) => {
  if (key.length <= MAX_VIEW_STATE_KEY_LENGTH) return key;
  let hash = 5381;
  for (let i = 0; i < key.length; i++)
    hash = (Math.imul(hash, 33) ^ key.charCodeAt(i)) >>> 0;
  return `table:~${hash.toString(36)}`;
};

function opikTable(target: HTMLElement | string, options: Options) {
  const root =
    typeof target === "string"
      ? document.querySelector<HTMLElement>(target)
      : target;
  if (!root) throw new Error(`opikTable: no element for "${String(target)}"`);

  if (!document.getElementById(STYLE_ID)) {
    const style = el("style");
    style.id = STYLE_ID;
    style.textContent = CSS;
    document.head.append(style);
  }

  const rows = Array.isArray(options.rows) ? options.rows : [];
  const columns: ResolvedColumn[] = (
    options.columns ??
    Object.keys(rows[0] ?? {}).map((key): Column => ({ key }))
  ).map((column) => {
    const type = column.type ?? inferType(rows, column.key);
    return {
      ...column,
      label: column.label ?? column.key,
      type,
      align: column.align ?? (NUMERIC_TYPES.has(type) ? "right" : "left"),
    };
  });
  const byKey = new Map(columns.map((column) => [column.key, column]));
  const pageSize = options.pageSize ?? DEFAULT_PAGE_SIZE;
  const paged = pageSize > 0;
  const menu = paged && options.pageSizeMenu === true;
  const pageSizes = [...new Set([...PAGE_SIZES, pageSize])].sort(
    (a, b) => a - b,
  );

  const defs: ColumnDef<Row>[] = columns.map((column) => ({
    id: column.key,
    accessorFn: (row) => sortValue(row[column.key], column.type),
    enableSorting: column.sortable !== false && column.type !== "json",
    sortUndefined: "last",
    sortDescFirst: NUMERIC_TYPES.has(column.type) || column.type === "datetime",
    sortingFn: (a, b, id) => {
      const x = a.getValue<unknown>(id);
      const y = b.getValue<unknown>(id);
      return typeof x === "number" && typeof y === "number"
        ? x - y
        : COLLATOR.compare(String(x), String(y));
    },
  }));

  const table = createTable<Row>({
    data: rows,
    columns: defs,
    state: {},
    onStateChange: () => {},
    renderFallbackValue: null,
    globalFilterFn: (row, id, filter: string) => {
      const needle = filter.trim().toLowerCase();
      const column = byKey.get(id);
      return (
        !needle ||
        (column !== undefined &&
          formatValue(row.original[id], column.type)
            .toLowerCase()
            .includes(needle))
      );
    },
    getColumnCanGlobalFilter: () => true,
    getCoreRowModel: getCoreRowModel(),
    getSortedRowModel: getSortedRowModel(),
    getFilteredRowModel: getFilteredRowModel(),
    getPaginationRowModel: paged ? getPaginationRowModel() : undefined,
  });

  const stateKey = fitKey(
    options.stateKey ?? (root.id ? `table:#${root.id}` : pathKey(root)),
  );
  const sortable = new Set(
    columns
      .filter((column) => column.sortable !== false && column.type !== "json")
      .map((column) => column.key),
  );
  const restore = (value: unknown): SavedTable => {
    if (!value || typeof value !== "object") return {};
    const {
      sort,
      widths: savedWidths,
      pageSize: size,
    } = value as {
      sort?: unknown;
      widths?: unknown;
      pageSize?: unknown;
    };
    const sorting = Array.isArray(sort)
      ? sort
          .filter(
            (item): item is { id: string; desc?: unknown } =>
              !!item &&
              typeof item === "object" &&
              typeof item.id === "string" &&
              sortable.has(item.id),
          )
          .slice(0, 1)
          .map((item) => ({ id: item.id, desc: item.desc === true }))
      : undefined;
    const widths =
      savedWidths && typeof savedWidths === "object"
        ? Object.fromEntries(
            Object.entries(savedWidths as Record<string, unknown>)
              .filter(
                (entry): entry is [string, number] =>
                  byKey.has(entry[0]) &&
                  typeof entry[1] === "number" &&
                  Number.isFinite(entry[1]),
              )
              .map(([key, width]) => [
                key,
                Math.max(MIN_WIDTH, Math.round(width)),
              ]),
          )
        : undefined;
    return {
      sorting:
        sorting && (sorting.length > 0 || (sort as unknown[]).length === 0)
          ? sorting
          : undefined,
      widths: widths && Object.keys(widths).length ? widths : undefined,
      pageSize:
        menu && typeof size === "number" && pageSizes.includes(size)
          ? size
          : undefined,
    };
  };

  cleanups.get(root)?.();
  cleanups.delete(root);
  const session = sessions.get(root);
  const previous = session?.restored ? session : undefined;
  const restored = previous !== undefined || columns.length > 0;
  const stored = previous ? {} : restore(store.get(stateKey));
  let touched = false;
  let widths: Widths = Object.fromEntries(
    Object.entries(previous?.widths ?? stored.widths ?? {}).filter(([key]) =>
      byKey.has(key),
    ),
  );
  let state: TableState = {
    ...table.initialState,
    sorting:
      previous?.state.sorting?.filter((item) => byKey.has(item.id)) ??
      stored.sorting ??
      (options.sort && byKey.has(options.sort.key)
        ? [{ id: options.sort.key, desc: options.sort.desc === true }]
        : []),
    globalFilter: options.search ? (previous?.state.globalFilter ?? "") : "",
    pagination: {
      pageIndex: paged ? (previous?.state.pagination.pageIndex ?? 0) : 0,
      pageSize: paged
        ? menu
          ? (previous?.state.pagination.pageSize ?? stored.pageSize ?? pageSize)
          : pageSize
        : Math.max(rows.length, 1),
    },
  };

  root.replaceChildren();
  const box = el("div", "ov-table");
  const scroll = el("div", "ov-table-scroll");
  if (options.maxHeight !== undefined) {
    scroll.style.maxHeight =
      typeof options.maxHeight === "number"
        ? `${options.maxHeight}px`
        : options.maxHeight;
  }
  const tableEl = el("table");
  const colgroup = el("colgroup");
  const cols = columns.map(() => el("col"));
  colgroup.append(...cols);
  const thead = el("thead");
  const tbody = el("tbody");
  const footer = el("div", "ov-table-footer");
  footer.hidden = true;
  tableEl.append(colgroup, thead, tbody);
  scroll.append(tableEl);

  if (options.search) {
    const wrapper = el("div", "ov-table-search");
    const input = el("input");
    input.type = "search";
    input.placeholder = "Search";
    input.setAttribute("aria-label", "Search");
    input.value = String(state.globalFilter ?? "");
    input.addEventListener("input", () => table.setGlobalFilter(input.value));
    wrapper.append(icon(ICONS.search), input);
    box.append(wrapper);
  }
  box.append(scroll, footer);
  root.append(box);

  const texts = columns.map((column) =>
    column.format
      ? []
      : [
          ...new Set(
            rows.map((row) => formatValue(row[column.key], column.type)),
          ),
        ],
  );
  let limits: Widths | null = null;
  const contentWidths = (): Widths => {
    if (limits) return limits;
    const font = getComputedStyle(tableEl).font;
    const last = columns.length - 1;
    limits = Object.fromEntries(
      columns.map((column, i) => {
        const padding =
          CELL_PADDING +
          (i === 0 ? EDGE_PADDING : 0) +
          (i === last ? EDGE_PADDING : 0);
        if (typeof column.width === "number")
          return [column.key, Math.max(MIN_WIDTH, column.width)];
        const [header, ...cells] = measure([column.label, ...texts[i]], font);
        const cellWidth = Math.max(0, ...cells);
        return [
          column.key,
          Math.ceil(
            Math.max(
              MIN_WIDTH - padding,
              header + SORT_ICON_WIDTH,
              column.format ? header + SORT_ICON_WIDTH : cellWidth,
            ) + padding,
          ),
        ];
      }),
    );
    return limits;
  };

  let shown: Widths = {};
  const capWidth = (key: string, width: number, available: number) =>
    Math.max(
      MIN_WIDTH,
      Math.min(
        width,
        available ? Math.max(contentWidths()[key] ?? width, available) : width,
      ),
    );
  const layout = () => {
    const available = scroll.clientWidth;
    const content = contentWidths();
    const sized = Object.fromEntries(
      Object.entries(widths)
        .filter(([key]) => byKey.has(key))
        .map(([key, width]) => [key, capWidth(key, width, available)]),
    );
    const used = Object.values(sized).reduce((sum, width) => sum + width, 0);
    const rest = Object.fromEntries(
      columns
        .filter(
          (column) => !Object.prototype.hasOwnProperty.call(sized, column.key),
        )
        .map((column) => [column.key, content[column.key]]),
    );
    shown = {
      ...sized,
      ...shareWidth(rest, available ? Math.max(0, available - used) : Infinity),
    };
    const spare =
      available -
      columns.reduce(
        (sum, column) => sum + (shown[column.key] ?? MIN_WIDTH),
        0,
      );
    if (available && spare > 0) {
      const growing = columns.filter(
        (column) => !Object.prototype.hasOwnProperty.call(sized, column.key),
      );
      const targets = growing.length ? growing : columns.slice(-1);
      const share = Math.floor(spare / targets.length);
      targets.forEach((column, i) => {
        shown[column.key] =
          (shown[column.key] ?? MIN_WIDTH) +
          share +
          (i === targets.length - 1 ? spare - share * targets.length : 0);
      });
    }
    let total = 0;
    columns.forEach((column, i) => {
      const width = shown[column.key] ?? MIN_WIDTH;
      cols[i].style.width = `${width}px`;
      total += width;
    });
    tableEl.style.width = `${total}px`;
  };

  const persist = () => {
    touched = true;
    store.set(stateKey, {
      sort: state.sorting.map(({ id, desc }) => ({ id, desc })),
      widths: Object.keys(widths).length ? widths : undefined,
      pageSize: menu ? state.pagination.pageSize : undefined,
    });
  };

  const resizeHandle = (column: ResolvedColumn) => {
    const handle = el("div", "ov-table-resize");
    handle.setAttribute("aria-hidden", "true");
    handle.addEventListener("click", (event) => event.stopPropagation());
    handle.addEventListener("pointerdown", (event) => {
      if (event.button !== 0) return;
      event.preventDefault();
      event.stopPropagation();
      handle.setPointerCapture(event.pointerId);
      handle.dataset.active = "";
      const start = event.clientX;
      const startWidth = shown[column.key] ?? MIN_WIDTH;
      const available = scroll.clientWidth;
      const onMove = (move: PointerEvent) => {
        widths = {
          ...widths,
          [column.key]: capWidth(
            column.key,
            startWidth + move.clientX - start,
            available,
          ),
        };
        layout();
      };
      const onUp = () => {
        handle.removeEventListener("pointermove", onMove);
        handle.removeEventListener("pointerup", onUp);
        handle.removeEventListener("pointercancel", onUp);
        delete handle.dataset.active;
        sessions.set(root, { state, widths, restored });
        if (widths[column.key] !== undefined) persist();
      };
      handle.addEventListener("pointermove", onMove);
      handle.addEventListener("pointerup", onUp);
      handle.addEventListener("pointercancel", onUp);
    });
    return handle;
  };

  const pageButton = (
    paths: string[],
    label: string,
    disabled: boolean,
    onClick: () => void,
  ) => {
    const button = el("button");
    button.type = "button";
    button.setAttribute("aria-label", label);
    button.disabled = disabled;
    button.append(icon(paths));
    button.addEventListener("click", onClick);
    return button;
  };

  const cellContent = (column: ResolvedColumn, value: unknown, row: Row) => {
    const td = el("td");
    td.dataset.align = column.align;
    td.dataset.type = column.type;
    const content = column.format
      ? column.format(value, row)
      : formatValue(value, column.type);
    if (typeof content === "string") {
      td.textContent = content;
      td.title =
        column.type === "cost" && !column.format && isNumeric(value)
          ? `$${asNumber(value)}`
          : content;
    } else if (content instanceof Node) {
      td.append(content);
    } else {
      td.textContent = String(content ?? EMPTY_VALUE);
    }
    return td;
  };

  let closeMenu: (() => void) | null = null;

  const render = () => {
    closeMenu?.();
    const headRow = el("tr");
    for (const header of table.getHeaderGroups()[0].headers) {
      const column = byKey.get(header.column.id)!;
      const th = el("th");
      th.dataset.align = column.align;
      if (header.column.getCanSort()) {
        const sorted = header.column.getIsSorted();
        const direction = sorted || header.column.getNextSortingOrder();
        const button = el("button", "ov-table-sort");
        button.type = "button";
        button.title = column.label;
        button.append(el("span", "", column.label));
        if (direction)
          button.append(
            icon(direction === "asc" ? ICONS.sortAsc : ICONS.sortDesc),
          );
        if (sorted) button.dataset.sorted = sorted;
        button.addEventListener("click", () => header.column.toggleSorting());
        th.setAttribute(
          "aria-sort",
          sorted === "asc"
            ? "ascending"
            : sorted === "desc"
              ? "descending"
              : "none",
        );
        th.append(button);
      } else {
        th.textContent = column.label;
        th.title = column.label;
      }
      th.append(resizeHandle(column));
      headRow.append(th);
    }
    thead.replaceChildren(headRow);

    const visible = table.getRowModel().rows;
    const body = visible.map((row) => {
      const tr = el("tr");
      for (const column of columns)
        tr.append(cellContent(column, row.original[column.key], row.original));
      return tr;
    });
    if (!body.length) {
      const tr = el("tr", "ov-table-empty");
      const td = el(
        "td",
        "",
        rows.length ? "No results" : (options.empty ?? "No results"),
      );
      td.colSpan = Math.max(columns.length, 1);
      tr.append(td);
      body.push(tr);
    }
    tbody.replaceChildren(...body);
    scroll.style.minHeight = `${Math.min(MIN_SCROLL_HEIGHT, tableEl.offsetHeight + 2)}px`;

    const total = table.getPrePaginationRowModel().rows.length;
    const focused = [...footer.querySelectorAll("button")].indexOf(
      document.activeElement as HTMLButtonElement,
    );
    if (!paged || total <= (menu ? pageSizes[0] : state.pagination.pageSize)) {
      footer.replaceChildren();
      footer.hidden = true;
      return;
    }
    footer.hidden = false;
    const first = state.pagination.pageIndex * state.pagination.pageSize;
    const buttons = el("div");
    buttons.append(
      pageButton(
        ICONS.previous,
        "Previous page",
        !table.getCanPreviousPage(),
        () => table.previousPage(),
      ),
      pageButton(ICONS.next, "Next page", !table.getCanNextPage(), () =>
        table.nextPage(),
      ),
    );
    const showing = el(
      "span",
      "",
      `Showing ${first + 1}-${first + visible.length} of ${total.toLocaleString("en-US")}`,
    );
    if (menu) {
      buttons.prepend(showing);
      footer.replaceChildren(sizeSelector(), buttons);
    } else footer.replaceChildren(showing, buttons);
    if (focused >= 0) {
      const target = footer.querySelectorAll("button")[focused];
      (target && !target.disabled
        ? target
        : footer.querySelector<HTMLButtonElement>("button:not(:disabled)")
      )?.focus();
    }
  };

  const sizeSelector = () => {
    const size = state.pagination.pageSize;
    const wrapper = el("div");
    const holder = el("div", "ov-table-size");
    const button = el("button");
    button.type = "button";
    button.setAttribute("aria-label", `Rows per page: ${size}`);
    button.setAttribute("aria-haspopup", "menu");
    button.setAttribute("aria-expanded", "false");
    button.append(String(size), icon(ICONS.chevronDown));
    const list = el("div", "ov-table-menu");
    list.setAttribute("role", "menu");
    list.setAttribute("aria-label", "Rows per page");
    list.hidden = true;
    const items = pageSizes.map((count) => {
      const item = el("div", "", String(count));
      item.setAttribute("role", "menuitemradio");
      item.setAttribute("aria-checked", String(count === size));
      item.tabIndex = -1;
      if (count === size) item.prepend(icon(ICONS.check));
      item.addEventListener("click", () => choose(count));
      return item;
    });
    list.append(...items);
    holder.append(button, list);
    wrapper.append(el("span", "", "Rows per page:"), holder);

    const onOutside = (event: PointerEvent) => {
      if (!holder.contains(event.target as Node)) close(false);
    };
    const open = (index: number) => {
      list.hidden = false;
      button.setAttribute("aria-expanded", "true");
      document.addEventListener("pointerdown", onOutside);
      closeMenu = () => close(false);
      items[index]?.focus();
    };
    const close = (refocus: boolean) => {
      list.hidden = true;
      button.setAttribute("aria-expanded", "false");
      document.removeEventListener("pointerdown", onOutside);
      closeMenu = null;
      if (refocus) button.focus();
    };
    const choose = (count: number) => {
      close(true);
      if (count !== state.pagination.pageSize) table.setPageSize(count);
    };
    const current = () => Math.max(pageSizes.indexOf(size), 0);

    button.addEventListener("click", () =>
      list.hidden ? open(current()) : close(false),
    );
    button.addEventListener("keydown", (event) => {
      if (event.key === "ArrowDown" || event.key === "ArrowUp") {
        event.preventDefault();
        open(current());
      }
    });
    list.addEventListener("keydown", (event) => {
      const index = items.indexOf(document.activeElement as HTMLDivElement);
      const move = (to: number) => {
        event.preventDefault();
        items[(to + items.length) % items.length].focus();
      };
      if (event.key === "ArrowDown") move(index + 1);
      else if (event.key === "ArrowUp") move(index - 1);
      else if (event.key === "Home") move(0);
      else if (event.key === "End") move(items.length - 1);
      else if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        if (index >= 0) choose(pageSizes[index]);
      } else if (event.key === "Escape") {
        event.preventDefault();
        close(true);
      } else if (event.key === "Tab") close(false);
    });
    return wrapper;
  };

  const update = (next: TableState) => {
    state = next;
    sessions.set(root, { state, widths, restored });
    table.setOptions((current) => ({ ...current, state }));
    render();
  };

  table.setOptions((prev) => ({
    ...prev,
    state,
    onStateChange: (updater) => {
      const next = typeof updater === "function" ? updater(state) : updater;
      if (next.globalFilter !== state.globalFilter)
        next.pagination = { ...next.pagination, pageIndex: 0 };
      const changed =
        next.sorting !== state.sorting ||
        (menu && next.pagination.pageSize !== state.pagination.pageSize);
      update(next);
      if (changed) persist();
    },
  }));
  if (paged && state.pagination.pageIndex >= table.getPageCount()) {
    state = {
      ...state,
      pagination: {
        ...state.pagination,
        pageIndex: Math.max(0, table.getPageCount() - 1),
      },
    };
    table.setOptions((current) => ({ ...current, state }));
  }
  sessions.set(root, { state, widths, restored });

  let unsubscribe: (() => void) | null = null;
  if (!previous && store.get(stateKey) === undefined)
    unsubscribe = store.subscribe(() => {
      unsubscribe?.();
      unsubscribe = null;
      const late = restore(store.get(stateKey));
      if (touched || (!late.sorting && !late.widths && !late.pageSize)) return;
      if (late.widths) {
        widths = late.widths;
        layout();
      }
      update({
        ...state,
        sorting: late.sorting ?? state.sorting,
        pagination: {
          pageIndex: 0,
          pageSize: late.pageSize ?? state.pagination.pageSize,
        },
      });
    });

  let lastWidth = -1;
  const resizeObserver = new ResizeObserver(() => {
    if (scroll.clientWidth === lastWidth) return;
    lastWidth = scroll.clientWidth;
    layout();
  });
  resizeObserver.observe(scroll);
  const onFonts = () => {
    limits = null;
    layout();
  };
  document.fonts?.addEventListener("loadingdone", onFonts);
  cleanups.set(root, () => {
    closeMenu?.();
    unsubscribe?.();
    resizeObserver.disconnect();
    document.fonts?.removeEventListener("loadingdone", onFonts);
  });

  render();
  layout();
}

Object.assign(window, { opikTable });
