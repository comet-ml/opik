import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { TooltipProvider } from "@/ui/tooltip";
import { formatDate } from "@/lib/date";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";
import { organizationListOf } from "@/lib/model-prices";
import type { ModelPriceCatalog, ModelPriceList } from "@/lib/model-prices";
import {
  ModelPricesAccess,
  ModelPricesAccessProvider,
} from "@/contexts/ModelPricesAccessContext";
import type {
  ModelPriceCatalogEntry,
  ModelPriceRow,
  PriceField,
} from "@/lib/model-prices";

const {
  LIST,
  HISTORY,
  CATALOG,
  DEFAULTS,
  GPT_4O_BUILT_IN,
  GPT_4O_MINI_BUILT_IN,
  catalogOf,
  defaultEntry,
  overrideEntry,
  customEntry,
  aliasEntry,
  mutateAsync,
  refetch,
  catalogState,
  historyState,
  fetchNextPage,
} = vi.hoisted(() => {
  type Prices = Partial<Record<PriceField, string | null>>;
  type Row = ModelPriceRow;
  type Entry = ModelPriceCatalogEntry;
  const rates = (prices: Prices = {}) => ({
    input_price: prices.input_price ?? null,
    output_price: prices.output_price ?? null,
    cache_read_price: prices.cache_read_price ?? null,
    cache_write_price: prices.cache_write_price ?? null,
  });
  const defaultEntry = (
    model: string,
    provider: string,
    builtIn: Prices,
  ): Entry => ({
    model,
    provider,
    type: "default",
    mode: "chat",
    built_in: rates(builtIn),
    prices: rates(builtIn),
    alias_prices: null,
    row: null,
  });
  const overrideEntry = (row: Row, builtIn: Prices, prices: Prices): Entry => ({
    model: row.model,
    provider: row.provider ?? "",
    type: "override",
    mode: "chat",
    built_in: rates(builtIn),
    prices: rates(prices),
    alias_prices: null,
    row,
  });
  const customEntry = (row: Row): Entry => ({
    model: row.model,
    provider: row.provider ?? "",
    type: "custom",
    mode: null,
    built_in: null,
    prices: rates(row),
    alias_prices: null,
    row,
  });
  const aliasEntry = (row: Row, aliasPrices?: Prices): Entry => ({
    model: row.model,
    provider: row.provider ?? "",
    type: "alias",
    mode: null,
    built_in: null,
    prices: rates(),
    alias_prices: aliasPrices ? rates(aliasPrices) : null,
    row,
  });
  const GPT_4O_BUILT_IN = {
    input_price: "2.5",
    output_price: "10",
    cache_read_price: "1.25",
  };
  const GPT_4O_MINI_BUILT_IN = { input_price: "0.15", output_price: "0.6" };
  const DEFAULTS = [
    defaultEntry("gpt-4o-mini", "openai", GPT_4O_MINI_BUILT_IN),
    defaultEntry("claude-sonnet-4-5", "anthropic", {
      input_price: "3",
      output_price: "15",
    }),
  ];
  const catalogOf = (
    version: number,
    rowEntries: Entry[],
    defaults: Entry[] = DEFAULTS,
  ) => ({ version, entries: [...rowEntries, ...defaults] });
  const gpt4o = {
    id: "row-1",
    model: "gpt-4o",
    provider: "openai",
    kind: "fixed" as const,
    input_price: "2",
    note: "Contract rate",
  };
  const acme = {
    id: "row-2",
    model: "acme-llama-70b",
    provider: "",
    kind: "fixed" as const,
    input_price: "0.6",
    output_price: "0.6",
  };
  const teamModel = {
    id: "row-3",
    model: "team-model",
    provider: "gateway",
    kind: "alias" as const,
    alias_of: { model: "claude-sonnet-4-5", provider: "anthropic" },
  };
  return {
    LIST: { version: 3, rows: [gpt4o, acme, teamModel] },
    HISTORY: {
      page: 1,
      size: 100,
      total: 1,
      content: [
        {
          list_version: 3,
          row_id: "row-1",
          action: "created" as const,
          after: gpt4o,
          created_at: "2026-11-01T10:00:00Z",
          created_by: "maria",
        },
      ],
    },
    CATALOG: catalogOf(3, [
      overrideEntry(gpt4o, GPT_4O_BUILT_IN, {
        ...GPT_4O_BUILT_IN,
        input_price: "2",
      }),
      customEntry(acme),
      aliasEntry(teamModel, { input_price: "3", output_price: "15" }),
    ]),
    DEFAULTS,
    GPT_4O_BUILT_IN,
    GPT_4O_MINI_BUILT_IN,
    catalogOf,
    defaultEntry,
    overrideEntry,
    customEntry,
    aliasEntry,
    mutateAsync: vi.fn(),
    refetch: vi.fn(),
    catalogState: { current: undefined as unknown },
    historyState: { current: undefined as unknown },
    fetchNextPage: vi.fn(),
  };
});

const { toast } = vi.hoisted(() => ({ toast: vi.fn() }));

vi.mock("@/ui/use-toast", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useToast: () => ({ toasts: [], toast, dismiss: vi.fn() }),
}));

vi.mock("@/lib/analytics/tracking", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/analytics/tracking")>()),
  trackEvent: vi.fn(),
}));

// The real CodeMirror editor does not mount under this environment (a duplicate
// @codemirror/state breaks its instanceof checks), so a textarea stands in for it.
vi.mock("@uiw/react-codemirror", () => ({
  default: ({
    value,
    onChange,
    placeholder,
  }: {
    value: string;
    onChange: (value: string) => void;
    placeholder?: string;
  }) => (
    <textarea
      value={value}
      placeholder={placeholder}
      onChange={(event) => onChange(event.target.value)}
    />
  ),
}));

vi.mock("@/api/model-prices/useModelPriceCatalog", () => ({
  default: () => ({
    data: catalogState.current ?? CATALOG,
    isPending: false,
    isError: false,
    refetch,
  }),
}));

vi.mock("@/api/model-prices/useModelPriceHistory", () => ({
  default: () =>
    historyState.current ?? {
      data: { pages: [HISTORY] },
      hasNextPage: false,
      fetchNextPage,
      isFetchingNextPage: false,
    },
}));

vi.mock("@/api/model-prices/useModelPricesReplaceMutation", () => ({
  default: () => ({ mutateAsync, isPending: false }),
}));

// DataTable waits 200 ms before a row click counts, so text can be selected.
vi.mock("@/shared/DataTable/useCustomRowClick", () => ({
  default: () => (_event: unknown, onClick: () => void) => onClick(),
}));

type BlockerOptions = {
  condition: boolean;
  title?: string;
  onLeave?: () => void;
};
const { blockerCalls } = vi.hoisted(() => ({
  blockerCalls: [] as BlockerOptions[],
}));

// The router's blocker needs a router; useNavigationBlocker.test.tsx covers it with one.
vi.mock("@tanstack/react-router", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useBlocker: () => ({ status: "idle", proceed: vi.fn(), reset: vi.fn() }),
}));

vi.mock("@/hooks/useNavigationBlocker", async (importOriginal) => {
  const { default: useNavigationBlocker } =
    await importOriginal<typeof import("@/hooks/useNavigationBlocker")>();
  const useRecordedNavigationBlocker = (options: BlockerOptions) => {
    blockerCalls.push(options);
    return useNavigationBlocker(options);
  };
  return { default: useRecordedNavigationBlocker };
});

const lastBlockerTitled = (title: string) =>
  blockerCalls.filter((options) => options.title === title).at(-1);

import CostCenterTab from "./CostCenterTab";

const tabTree = (access?: ModelPricesAccess) => (
  <QueryParamProvider adapter={WindowHistoryAdapter}>
    <TooltipProvider>
      {access ? (
        <ModelPricesAccessProvider value={access}>
          <CostCenterTab />
        </ModelPricesAccessProvider>
      ) : (
        <CostCenterTab />
      )}
    </TooltipProvider>
  </QueryParamProvider>
);

const renderTab = (access?: ModelPricesAccess) => render(tabTree(access));

const withFilters = (filters: object[]) =>
  window.history.replaceState(
    {},
    "",
    `/?prices_filters=${encodeURIComponent(JSON.stringify(filters))}`,
  );

const ADMIN: ModelPricesAccess = {
  canEdit: true,
  isPending: false,
  organizationName: "Acme",
};

const tableRows = () =>
  Array.from(document.querySelectorAll<HTMLElement>("tbody tr[data-row-id]"));

const shownModels = () =>
  tableRows().map((row) => row.querySelectorAll("td")[1]?.textContent);

// By the model cell alone: an alias's Price from cell shows the model it uses.
const rowOf = (model: string) =>
  tableRows().find(
    (row) => row.querySelectorAll("td")[1]?.textContent === model,
  )!;

const sortByModel = () =>
  fireEvent.click(
    within(screen.getByRole("columnheader", { name: /Model/ })).getByText(
      "Model",
    ),
  );

const pinButton = (model: string) =>
  within(rowOf(model)).getByRole("button", {
    name: /^(Pin to the top|Unpin)$/,
  });

const openRow = (model: string) => fireEvent.click(rowOf(model));

const priceInput = (label: string) =>
  screen.getByRole("textbox", { name: `${label} price per 1M tokens` });

const priceLine = (label: string) =>
  priceInput(label).closest<HTMLElement>('[data-testid="model-price-line"]')!;

const replaceResult = (dryRun: boolean, warnings: unknown[] = []) => ({
  version: dryRun ? 3 : 4,
  saved: !dryRun,
  created: [],
  updated: [],
  deleted: [],
  unchanged: 2,
  warnings,
});

const sentRows = () => mutateAsync.mock.lastCall![0].request.rows;

const [GPT_4O_ENTRY, ACME_ENTRY, TEAM_MODEL_ENTRY] = CATALOG.entries;

const catalogOfList = ({
  rows,
  ...settings
}: ModelPriceList): ModelPriceCatalog => ({
  ...settings,
  entries: [
    ...rows.map((row) => {
      const entry = CATALOG.entries.find(
        (candidate) => candidate.row?.id === row.id,
      );
      return entry ? { ...entry, row } : customEntry(row);
    }),
    ...DEFAULTS,
  ],
});

const shownList = () =>
  organizationListOf((catalogState.current as ModelPriceCatalog) ?? CATALOG);

const CATALOG_WITH_ALIAS_OF_ACME = catalogOf(3, [
  GPT_4O_ENTRY,
  ACME_ENTRY,
  aliasEntry({
    ...LIST.rows[2],
    alias_of: { model: "acme-llama-70b", provider: "" },
  }),
]);

// The picker hands typed text on after a short pause, or at once when the
// field loses focus, as it does when someone clicks Save.
const typeModelName = (value: string) => {
  const field = screen.getByLabelText("Model name");
  fireEvent.focus(field);
  fireEvent.change(field, { target: { value } });
  fireEvent.blur(field);
};

const clickOutside = async () => {
  // Radix starts listening for outside clicks a tick after a sheet opens, and
  // a modal acts on an outside press only once its click arrives.
  await act(() => new Promise((resolve) => setTimeout(resolve, 0)));
  fireEvent.pointerDown(document.body);
  fireEvent.click(document.body);
};

describe("CostCenterTab", () => {
  beforeEach(() => {
    mutateAsync.mockReset();
    refetch.mockReset();
    toast.mockReset();
    vi.mocked(trackEvent).mockReset();
    window.history.replaceState({}, "", "/");
    window.localStorage.clear();
    window.localStorage.setItem("cost-center:type-default-applied", "true");
    catalogState.current = undefined;
    historyState.current = undefined;
    fetchNextPage.mockReset();
  });

  describe("access", () => {
    it("shows the catalog read-only to an organization member", () => {
      renderTab({ canEdit: false, isPending: false, organizationName: "Acme" });

      expect(
        screen.getByText("View only · ask an organization admin"),
      ).toBeVisible();
      expect(screen.queryByRole("button", { name: /Add model/ })).toBeNull();
      expect(screen.queryByRole("button", { name: /Batch update/ })).toBeNull();

      openRow("gpt-4o");

      expect(priceInput("Input")).toHaveAttribute("readonly");
      expect(screen.queryByRole("button", { name: "Save changes" })).toBeNull();
      expect(screen.queryByRole("button", { name: /Add price/ })).toBeNull();
    });

    it("hides the controls a member can't use on a custom model", () => {
      renderTab({ canEdit: false, isPending: false, organizationName: "Acme" });

      openRow("acme-llama-70b");

      expect(priceInput("Input")).toHaveAttribute("readonly");
      expect(screen.queryByRole("radio", { name: "Set prices" })).toBeNull();
      expect(screen.queryByText(/billed at the input price/)).toBeNull();
    });

    it("stays read-only while the role is loading, without the view-only badge", () => {
      renderTab({ canEdit: true, isPending: true, organizationName: "Acme" });

      expect(screen.queryByRole("button", { name: /Add model/ })).toBeNull();
      expect(
        screen.queryByText("View only · ask an organization admin"),
      ).toBeNull();
    });

    it("lets everyone edit on open source, where there is no organization", () => {
      renderTab();

      expect(screen.queryByText(/Changes apply to spans logged/)).toBeNull();
      expect(screen.queryByText(/One list for every workspace/)).toBeNull();
      expect(screen.getByRole("button", { name: /Add model/ })).toBeVisible();
      expect(
        screen.getByRole("button", { name: /Batch update/ }),
      ).toBeVisible();
    });

    it("doesn't claim who may edit while the access is still loading", () => {
      renderTab({ canEdit: true, isPending: true });

      expect(
        screen.getByText(/Checking who can edit these prices\./),
      ).toBeVisible();
    });
  });

  it("opens the price history in a side sheet from the History button", async () => {
    renderTab(ADMIN);

    expect(screen.queryByTestId("model-price-history")).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "History" }));

    const sheet = await screen.findByTestId("model-price-history");
    expect(within(sheet).getByText("v3")).toBeVisible();
    expect(within(sheet).getByText("maria")).toBeVisible();

    fireEvent.click(screen.getByRole("button", { name: "Close" }));

    await waitFor(() =>
      expect(screen.queryByTestId("model-price-history")).toBeNull(),
    );
  });

  it("shows every version of a long history and loads older ones on request", async () => {
    const entry = (version: number, model: string) => ({
      ...HISTORY.content[0],
      list_version: version,
      row_id: model,
      after: { ...HISTORY.content[0].after, model },
    });
    const firstPage = {
      ...HISTORY,
      total: 4,
      content: [entry(5, "model-a"), entry(4, "model-b")],
    };
    const olderPage = {
      ...HISTORY,
      page: 2,
      total: 4,
      content: [entry(4, "model-c"), entry(3, "model-d")],
    };
    historyState.current = {
      data: { pages: [firstPage] },
      hasNextPage: true,
      fetchNextPage,
      isFetchingNextPage: false,
    };
    const { rerender } = renderTab(ADMIN);

    fireEvent.click(screen.getByRole("button", { name: "History" }));
    const sheet = await screen.findByTestId("model-price-history");

    expect(within(sheet).getByText("v5")).toBeVisible();
    expect(within(sheet).queryByText("v4")).toBeNull();

    fireEvent.click(
      within(sheet).getByRole("button", { name: "Load older versions" }),
    );
    expect(fetchNextPage).toHaveBeenCalledTimes(1);

    historyState.current = {
      data: { pages: [firstPage, olderPage] },
      hasNextPage: false,
      fetchNextPage,
      isFetchingNextPage: false,
    };
    rerender(tabTree(ADMIN));

    expect(within(sheet).getByText("v4")).toBeVisible();
    expect(within(sheet).getByText("v3")).toBeVisible();
    expect(
      within(sheet).getByText(/added model-b .*added model-c/),
    ).toBeVisible();
    expect(
      within(sheet).queryByRole("button", { name: "Load older versions" }),
    ).toBeNull();
  });

  describe("catalog", () => {
    it("leaves an alias named like a default alone when the default is saved", async () => {
      const aliasLikeMini = {
        id: "row-9",
        model: "gpt-4o-mini",
        provider: "openai",
        kind: "alias" as const,
        alias_of: { model: "gpt-4o", provider: "openai" },
      };
      catalogState.current = catalogOf(3, [
        ...CATALOG.entries.slice(0, 3),
        aliasEntry(aliasLikeMini, GPT_4O_BUILT_IN),
      ]);
      renderTab(ADMIN);

      const defaultRow = tableRows().find(
        (row) =>
          within(row).queryByText("gpt-4o-mini", { exact: true }) &&
          within(row).queryByText("Opik"),
      )!;
      fireEvent.click(defaultRow);

      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();
      fireEvent.change(priceInput("Output"), { target: { value: "0.5" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        await screen.findByText(/This model already has an organization price/),
      ).toBeInTheDocument();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("says which row prices a default's spans, and starts from what they pay with nothing to save yet", () => {
      const anyProviderMini = {
        id: "row-9",
        model: "gpt-4o-mini",
        provider: "",
        kind: "fixed" as const,
        input_price: "0.1",
      };
      const datedMini = defaultEntry(
        "gpt-4o-mini-2024-07-18",
        "openai",
        GPT_4O_MINI_BUILT_IN,
      );
      catalogState.current = catalogOf(
        3,
        [customEntry(anyProviderMini)],
        [
          {
            ...datedMini,
            prices: { ...datedMini.prices, input_price: "0.1" },
            priced_by: { model: "gpt-4o-mini", provider: "" },
          },
        ],
      );
      renderTab(ADMIN);

      openRow("gpt-4o-mini-2024-07-18");

      expect(screen.getByTestId("model-price-priced-by")).toHaveTextContent(
        "Priced by your row gpt-4o-mini (Any provider). A price saved here is for openai only",
      );
      expect(priceInput("Input")).toHaveValue("0.1");
      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();

      fireEvent.change(priceInput("Output"), { target: { value: "0.5" } });

      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeEnabled();
    });

    it("shows a dated name an organization row prices as that row, in the table and the drawer", () => {
      const mini = {
        id: "row-9",
        model: "gpt-4o-mini",
        provider: "openai",
        kind: "fixed" as const,
        input_price: "0.3",
      };
      const datedMini = defaultEntry(
        "gpt-4o-mini-2024-07-18",
        "openai",
        GPT_4O_MINI_BUILT_IN,
      );
      catalogState.current = catalogOf(
        3,
        [overrideEntry(mini, GPT_4O_MINI_BUILT_IN, { input_price: "0.3" })],
        [
          {
            ...datedMini,
            prices: { ...datedMini.prices, input_price: "0.3" },
            priced_by: { model: "gpt-4o-mini", provider: "openai" },
          },
        ],
      );
      renderTab(ADMIN);

      expect(rowOf("gpt-4o-mini-2024-07-18")).toHaveTextContent("Custom");
      expect(rowOf("gpt-4o-mini-2024-07-18")).not.toHaveTextContent("Opik");

      openRow("gpt-4o-mini-2024-07-18");
      expect(
        within(screen.getByRole("dialog")).getByTestId("model-price-priced-by"),
      ).toHaveTextContent("Priced by your row gpt-4o-mini (openai)");
    });

    it("shows a vendor-prefixed row on an aggregator over the vendor's built-in price", () => {
      catalogState.current = catalogOf(3, [
        ...CATALOG.entries.slice(0, 3),
        overrideEntry(
          {
            id: "row-4",
            model: "openai/gpt-4o-mini",
            provider: "openrouter",
            kind: "fixed",
            output_price: "0.5",
          },
          GPT_4O_MINI_BUILT_IN,
          { input_price: "0.15", output_price: "0.5" },
        ),
      ]);
      renderTab(ADMIN);

      const row = rowOf("openai/gpt-4o-mini");
      expect(within(row).getByText("Custom")).toBeVisible();
      expect(within(row).getByText("$0.150")).toBeVisible();
      expect(within(row).getByText("$0.500")).toBeVisible();
    });

    it("shows each model exactly as the catalog returns it", () => {
      const gpt4oPrices = {
        input_price: "2.5",
        output_price: "8",
        cache_read_price: "1.25",
      };
      catalogState.current = catalogOf(
        5,
        [
          overrideEntry(
            {
              id: "row-1",
              model: "gpt-4o",
              provider: "openai",
              kind: "fixed",
              output_price: "8",
            },
            GPT_4O_BUILT_IN,
            gpt4oPrices,
          ),
          ACME_ENTRY,
          aliasEntry(
            {
              id: "row-3",
              model: "gpt-4o-mini",
              provider: "openai",
              kind: "alias",
              alias_of: { model: "gpt-4o", provider: "openai" },
            },
            gpt4oPrices,
          ),
        ],
        [
          defaultEntry("o9-preview", "openai", {
            input_price: "30",
            output_price: "120",
          }),
        ],
      );
      renderTab(ADMIN);

      expect(shownModels()).toEqual([
        "acme-llama-70b",
        "gpt-4o",
        "gpt-4o-mini",
        "o9-preview",
      ]);
      expect(screen.getByText(/^Showing 1-4 of 4/)).toBeInTheDocument();
      const shown = (model: string) =>
        Array.from(rowOf(model).querySelectorAll("td")).map(
          (cell) => cell.textContent,
        );
      expect(shown("gpt-4o")).toEqual(
        expect.arrayContaining(["Custom", "$2.50", "$8.00"]),
      );
      expect(shown("gpt-4o-mini")).toEqual(
        expect.arrayContaining(["Custom", "$2.50", "$8.00"]),
      );
      expect(shown("o9-preview")).toEqual(
        expect.arrayContaining(["Opik", "$30.00", "$120.00"]),
      );
      expect(shown("acme-llama-70b")).toEqual(
        expect.arrayContaining(["Custom", "$0.600"]),
      );
    });

    it("shows the organization's rows and the built-in prices from the catalog", () => {
      renderTab(ADMIN);

      expect(shownModels()).toEqual([
        "acme-llama-70b",
        "gpt-4o",
        "team-model",
        "claude-sonnet-4-5",
        "gpt-4o-mini",
      ]);
      expect(within(rowOf("gpt-4o")).getByText("Custom")).toBeVisible();
      expect(within(rowOf("gpt-4o")).getByText("$2.00")).toBeVisible();
      expect(within(rowOf("gpt-4o")).getByText("$10.00")).toBeVisible();
      expect(
        within(rowOf("acme-llama-70b")).getAllByText("$0.600"),
      ).toHaveLength(2);
      expect(within(rowOf("gpt-4o-mini")).getByText("Opik")).toBeVisible();
      expect(within(rowOf("acme-llama-70b")).getByText("Custom")).toBeVisible();
      expect(
        within(rowOf("acme-llama-70b")).getByText("Any provider"),
      ).toBeVisible();
      expect(within(rowOf("team-model")).getByText("$3.00")).toBeVisible();
      expect(within(rowOf("team-model")).getByText("$15.00")).toBeVisible();
      expect(within(rowOf("team-model")).getByText("Custom")).toBeVisible();
    });

    it("shows the columns saved in this browser", () => {
      window.localStorage.setItem(
        "cost-center:selected-columns",
        JSON.stringify(["provider", "cache_read_price"]),
      );
      renderTab(ADMIN);

      expect(
        screen.getByRole("columnheader", { name: /Cache read/ }),
      ).toBeVisible();
      expect(within(rowOf("gpt-4o")).getByText("$1.25")).toBeVisible();
      expect(screen.queryByRole("columnheader", { name: /Input/ })).toBeNull();
    });

    it("adds a cache column from the Columns menu", async () => {
      renderTab(ADMIN);

      expect(
        screen.queryByRole("columnheader", { name: /Cache read/ }),
      ).toBeNull();

      fireEvent.pointerDown(
        screen.getByTestId("columns-button"),
        new PointerEvent("pointerdown", { bubbles: true, button: 0 }),
      );
      fireEvent.click(
        await screen.findByRole("button", { name: /^Cache read/ }),
      );
      fireEvent.keyDown(document.activeElement!, { key: "Escape" });

      expect(
        await screen.findByRole("columnheader", { name: /Cache read/ }),
      ).toBeVisible();
    });

    it("sorts by model in both directions", () => {
      renderTab(ADMIN);

      sortByModel();

      expect(shownModels()[0]).toBe("team-model");
    });

    it("sorts by input price in both directions, ties by model", () => {
      renderTab(ADMIN);
      const sortByInput = () =>
        fireEvent.click(
          within(
            screen.getByRole("columnheader", { name: /^Input/ }),
          ).getByText(/^Input/),
        );

      sortByInput();
      expect(shownModels()).toEqual([
        "gpt-4o-mini",
        "acme-llama-70b",
        "gpt-4o",
        "claude-sonnet-4-5",
        "team-model",
      ]);

      sortByInput();
      expect(shownModels()).toEqual([
        "claude-sonnet-4-5",
        "team-model",
        "gpt-4o",
        "acme-llama-70b",
        "gpt-4o-mini",
      ]);
    });

    it("remembers the sort in this browser", () => {
      const { unmount } = renderTab(ADMIN);

      sortByModel();
      expect(shownModels()[0]).toBe("team-model");

      unmount();
      window.history.replaceState({}, "", "/");
      renderTab(ADMIN);

      expect(shownModels()[0]).toBe("team-model");
    });

    it("goes back to the first page when the sort changes", () => {
      catalogState.current = catalogOf(3, CATALOG.entries.slice(0, 3), [
        ...DEFAULTS,
        ...Array.from({ length: 30 }, (_, i) =>
          defaultEntry(`zz-model-${String(i).padStart(2, "0")}`, "openai", {
            input_price: "1",
            output_price: "2",
          }),
        ),
      ]);
      renderTab(ADMIN);
      fireEvent.click(
        document.querySelector(".lucide-chevron-right")!.closest("button")!,
      );
      expect(screen.getByText(/^Showing 26-/)).toBeInTheDocument();

      sortByModel();

      expect(screen.getByText(/^Showing 1-25/)).toBeInTheDocument();
    });

    it.each([
      ["the model", "LLAMA", ["acme-llama-70b"]],
      ["the provider", "gateway", ["team-model"]],
      [
        "the model an alias points to",
        "sonnet",
        ["team-model", "claude-sonnet-4-5"],
      ],
    ])("finds rows by %s", async (_, needle, expected) => {
      renderTab(ADMIN);

      fireEvent.change(
        screen.getByPlaceholderText("Search models or providers"),
        {
          target: { value: needle },
        },
      );

      await waitFor(() => expect(shownModels()).toEqual(expected));
    });

    it("says when nothing matches", async () => {
      renderTab(ADMIN);

      fireEvent.change(
        screen.getByPlaceholderText("Search models or providers"),
        {
          target: { value: "zzz" },
        },
      );

      expect(await screen.findByText("No matching results")).toBeVisible();
    });

    it("lets the search box shrink to a phone-width screen", () => {
      renderTab(ADMIN);

      expect(
        screen.getByPlaceholderText("Search models or providers").parentElement,
      ).toHaveClass("w-[320px]", "max-w-full");
    });

    it("filters by type from the filter chips", () => {
      withFilters([
        {
          id: "f1",
          field: "type",
          type: "string",
          operator: "=",
          value: "default",
        },
      ]);
      renderTab(ADMIN);

      expect(shownModels()).toEqual(["claude-sonnet-4-5", "gpt-4o-mini"]);
      expect(
        screen.getByRole("button", { name: /^Price from/ }),
      ).toHaveTextContent("Opik");
    });

    it("starts on Not default when the organization has its own prices", async () => {
      window.localStorage.removeItem("cost-center:type-default-applied");
      renderTab(ADMIN);

      await waitFor(() =>
        expect(shownModels()).toEqual([
          "acme-llama-70b",
          "gpt-4o",
          "team-model",
        ]),
      );
      expect(
        screen.getByRole("button", { name: /^Price from/ }),
      ).toHaveTextContent("Custom");
    });

    it("keeps the type filter cleared once the user clears it", async () => {
      window.localStorage.removeItem("cost-center:type-default-applied");
      const { unmount } = renderTab(ADMIN);
      await waitFor(() => expect(shownModels()).toHaveLength(3));

      fireEvent.click(screen.getByTestId("filter-chips-clear-all"));
      await waitFor(() => expect(shownModels()).toHaveLength(5));

      unmount();
      window.history.replaceState({}, "", "/");
      renderTab(ADMIN);

      expect(shownModels()).toHaveLength(5);
    });

    it("shows every price when the organization has none of its own", () => {
      window.localStorage.removeItem("cost-center:type-default-applied");
      catalogState.current = catalogOf(
        0,
        [],
        [defaultEntry("gpt-4o", "openai", GPT_4O_BUILT_IN), ...DEFAULTS],
      );
      renderTab(ADMIN);

      expect(shownModels()).toEqual([
        "claude-sonnet-4-5",
        "gpt-4o",
        "gpt-4o-mini",
      ]);
    });

    it("shows everything the organization changed with Not default", () => {
      withFilters([
        {
          id: "f1",
          field: "type",
          type: "string",
          operator: "=",
          value: "not_default",
        },
      ]);
      renderTab(ADMIN);

      expect(shownModels()).toEqual(["acme-llama-70b", "gpt-4o", "team-model"]);
    });

    it("picks a type from the Price from chip list", async () => {
      renderTab(ADMIN);

      fireEvent.pointerDown(
        screen.getByRole("button", { name: /^Price from/ }),
        new PointerEvent("pointerdown", { bubbles: true, button: 0 }),
      );
      expect(
        (await screen.findAllByRole("menuitem")).map(
          (item) => item.textContent,
        ),
      ).toEqual(["Opik", "Custom"]);
      fireEvent.click(screen.getByRole("menuitem", { name: "Custom" }));

      await waitFor(() =>
        expect(shownModels()).toEqual([
          "acme-llama-70b",
          "gpt-4o",
          "team-model",
        ]),
      );
    });

    it("finds models with no provider through the Any provider option", () => {
      withFilters([
        {
          id: "f1",
          field: "provider",
          type: "string",
          operator: "=",
          value: "Any provider",
        },
      ]);
      renderTab(ADMIN);

      expect(shownModels()).toEqual(["acme-llama-70b"]);
    });

    it("puts exact matches first when searching", async () => {
      renderTab(ADMIN);

      fireEvent.change(
        screen.getByPlaceholderText("Search models or providers"),
        {
          target: { value: "gpt-4o" },
        },
      );

      await waitFor(() =>
        expect(shownModels()).toEqual(["gpt-4o", "gpt-4o-mini"]),
      );
    });

    it.each([
      ["model", "acme-finetune-llama-3-70b-instruct-v3"],
      ["provider", "acme-internal-gateway-eu-west"],
    ])("shows a long %s name in full in a tooltip", async (_, name) => {
      catalogState.current = catalogOf(3, [
        ...CATALOG.entries.slice(0, 3),
        customEntry({
          model: "acme-finetune-llama-3-70b-instruct-v3",
          provider: "acme-internal-gateway-eu-west",
          kind: "fixed",
          input_price: "1",
        }),
      ]);
      renderTab(ADMIN);

      const cell = within(
        rowOf("acme-finetune-llama-3-70b-instruct-v3"),
      ).getByText(name);
      expect(cell).toHaveClass("truncate");

      fireEvent.mouseEnter(cell);

      await waitFor(() => expect(screen.getAllByText(name)).toHaveLength(2));
    });
  });

  describe("note column", () => {
    const LONG_NOTE =
      "Negotiated with the vendor in Q3. Renews every January, so check the invoice before then.";

    const openColumnsMenu = () =>
      fireEvent.pointerDown(
        screen.getByTestId("columns-button"),
        new PointerEvent("pointerdown", { bubbles: true, button: 0 }),
      );

    const noteMenuItem = () => screen.findByRole("button", { name: /^Note/ });

    const columnNames = () =>
      screen
        .getAllByRole("columnheader")
        .map((header) => header.textContent)
        .filter(Boolean);

    const noteCellOf = (model: string) => {
      const index = screen
        .getAllByRole("columnheader")
        .findIndex((header) => header.textContent === "Note");
      return rowOf(model).querySelectorAll("td")[index];
    };

    const showNoteColumn = () =>
      window.localStorage.setItem(
        "cost-center:selected-columns",
        JSON.stringify(["provider", "note"]),
      );

    it("is hidden by default but listed in the Columns menu", async () => {
      renderTab(ADMIN);

      expect(screen.queryByRole("columnheader", { name: /Note/ })).toBeNull();

      openColumnsMenu();

      expect(
        within(await noteMenuItem()).getByRole("checkbox"),
      ).not.toBeChecked();
    });

    it("can be switched on from the Columns menu and sits after Last updated", async () => {
      renderTab(ADMIN);

      openColumnsMenu();
      fireEvent.click(await noteMenuItem());
      fireEvent.keyDown(document.activeElement!, { key: "Escape" });

      expect(
        await screen.findByRole("columnheader", { name: /Note/ }),
      ).toBeVisible();
      expect(columnNames().slice(-2)).toEqual(["Last updated", "Note"]);
      expect(noteCellOf("gpt-4o")).toHaveTextContent("Contract rate");
    });

    it("shows the note on one line with the full text in a tooltip", async () => {
      catalogState.current = catalogOf(3, [
        { ...GPT_4O_ENTRY, row: { ...LIST.rows[0], note: LONG_NOTE } },
        ACME_ENTRY,
        TEAM_MODEL_ENTRY,
      ]);
      showNoteColumn();
      renderTab(ADMIN);

      const note = within(noteCellOf("gpt-4o")).getByText(LONG_NOTE);
      expect(note).toHaveClass("truncate");

      fireEvent.pointerMove(note, { pointerType: "mouse" });

      expect(
        await screen.findByRole("tooltip", {}, { timeout: 2000 }),
      ).toHaveTextContent(LONG_NOTE);
    });

    it("shows a dash for a row without a note", () => {
      showNoteColumn();
      renderTab(ADMIN);

      expect(noteCellOf("acme-llama-70b")).toHaveTextContent(/^-$/);
      expect(noteCellOf("gpt-4o-mini")).toHaveTextContent(/^-$/);
      expect(noteCellOf("team-model")).toHaveTextContent(/^-$/);
    });

    it("can be switched on when the column order saved in this browser predates it", async () => {
      window.localStorage.setItem(
        "cost-center:columns-order",
        JSON.stringify([
          "last_updated_at",
          "provider",
          "type",
          "input_price",
          "output_price",
          "cache_read_price",
          "cache_write_price",
        ]),
      );
      renderTab(ADMIN);

      openColumnsMenu();
      fireEvent.click(await noteMenuItem());
      fireEvent.keyDown(document.activeElement!, { key: "Escape" });

      expect(
        await screen.findByRole("columnheader", { name: /Note/ }),
      ).toBeVisible();
      expect(columnNames()).toEqual([
        "Model",
        "Last updated",
        "Provider",
        "Price from",
        "Input /1M tok",
        "Output /1M tok",
        "Note",
      ]);
      expect(noteCellOf("gpt-4o")).toHaveTextContent("Contract rate");
    });
  });

  describe("hidden price columns", () => {
    const openColumnsMenu = () =>
      fireEvent.pointerDown(
        screen.getByTestId("columns-button"),
        new PointerEvent("pointerdown", { bubbles: true, button: 0 }),
      );

    const hiddenCount = () => screen.queryByTestId("hidden-price-columns");

    const columnsTooltip = () => {
      fireEvent.pointerMove(screen.getByTestId("columns-button"), {
        pointerType: "mouse",
      });
      return screen.findByRole("tooltip", {}, { timeout: 2000 });
    };

    it("shows no count when every price column is shown", async () => {
      window.localStorage.setItem(
        "cost-center:selected-columns",
        JSON.stringify([
          "provider",
          "input_price",
          "output_price",
          "cache_read_price",
          "cache_write_price",
        ]),
      );
      renderTab(ADMIN);

      expect(hiddenCount()).toBeNull();
      expect(await columnsTooltip()).toHaveTextContent(/^Columns$/);
    });

    it("counts the hidden price columns and names them in the tooltip", async () => {
      renderTab(ADMIN);

      expect(hiddenCount()).toHaveTextContent(/^\+2$/);
      expect(await columnsTooltip()).toHaveTextContent(
        /^Columns · 2 price fields hidden: Cache read, Cache write$/,
      );
    });

    it("updates as price columns are switched on and off", async () => {
      renderTab(ADMIN);

      openColumnsMenu();
      fireEvent.click(
        await screen.findByRole("button", { name: /^Cache read/ }),
      );
      expect(hiddenCount()).toHaveTextContent(/^\+1$/);

      fireEvent.click(screen.getByRole("button", { name: /^Cache write/ }));
      expect(hiddenCount()).toBeNull();

      fireEvent.click(screen.getByRole("button", { name: /^Input/ }));
      expect(hiddenCount()).toHaveTextContent(/^\+1$/);
      fireEvent.keyDown(document.activeElement!, { key: "Escape" });

      expect(await columnsTooltip()).toHaveTextContent(
        /^Columns · 1 price field hidden: Input$/,
      );
    });
  });

  describe("a row only custom rates price, while they are off", () => {
    it("can't be saved without a token price, so the rates the server leaves out aren't deleted", () => {
      catalogState.current = catalogOf(3, [
        GPT_4O_ENTRY,
        customEntry({
          id: "row-9",
          model: "acme-transcribe",
          provider: "",
          kind: "fixed",
        }),
      ]);
      renderTab(ADMIN);

      openRow("acme-transcribe");
      expect(
        screen.getByText(/they're this model's only saved prices/),
      ).toBeInTheDocument();
      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Edited" },
      });

      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("can be saved once it has a token price, keeping its rates", async () => {
      catalogState.current = catalogOf(3, [
        GPT_4O_ENTRY,
        customEntry({
          id: "row-9",
          model: "acme-transcribe",
          provider: "",
          kind: "fixed",
        }),
      ]);
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("acme-transcribe");
      expect(
        screen.getByText(/Add a token price to save it\./),
      ).toBeInTheDocument();
      fireEvent.click(screen.getByRole("button", { name: "Add price" }));
      fireEvent.change(priceInput("Input"), { target: { value: "1" } });

      expect(
        screen.getByText(
          /Saving keeps this model's custom rates, and they bill again once custom rates are back on\.$/,
        ),
      ).toBeInTheDocument();
      expect(
        screen.getByRole("button", { name: "Delete model" }),
      ).toBeDisabled();
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));

      const sent = sentRows().find(
        (row: ModelPriceRow) => row.model === "acme-transcribe",
      );
      expect(sent).toMatchObject({ input_price: "1" });
      expect(sent).not.toHaveProperty("custom_rates");
    });

    it("can't be deleted from the table or its panel", () => {
      catalogState.current = catalogOf(3, [
        GPT_4O_ENTRY,
        customEntry({
          id: "row-9",
          model: "acme-transcribe",
          provider: "",
          kind: "fixed",
        }),
      ]);
      renderTab(ADMIN);

      expect(
        screen.getByRole("button", { name: "Delete: acme-transcribe" }),
      ).toBeDisabled();
      expect(
        screen.getByRole("button", { name: "Restore all defaults: gpt-4o" }),
      ).toBeEnabled();
      openRow("acme-transcribe");
      expect(
        screen.getByRole("button", { name: "Delete model" }),
      ).toBeDisabled();
    });

    it("saves once it has a token price, and leaves the rates to the server", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      catalogState.current = catalogOf(3, [
        {
          ...defaultEntry("gpt-4o", "openai", GPT_4O_BUILT_IN),
          row: {
            id: "row-5",
            model: "gpt-4o",
            provider: "openai",
            kind: "fixed",
          },
        },
        ACME_ENTRY,
      ]);
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(screen.getByText(/Add a token price to save it/)).toBeVisible();
      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();

      fireEvent.change(priceInput("Input"), { target: { value: "2" } });

      expect(screen.queryByText(/Add a token price to save it/)).toBeNull();
      expect(
        screen.getByText(/Saving keeps this model's custom rates/),
      ).toBeVisible();
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows()).toContainEqual({
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "2",
      });
    });
  });

  describe("pinning", () => {
    it("shows pinned rows first and remembers them", () => {
      const { unmount } = renderTab(ADMIN);

      fireEvent.click(pinButton("gpt-4o-mini"));

      expect(shownModels()[0]).toBe("gpt-4o-mini");
      expect(pinButton("gpt-4o-mini")).toHaveAttribute("aria-pressed", "true");
      expect(screen.queryByRole("dialog")).toBeNull();

      unmount();
      renderTab(ADMIN);

      expect(shownModels()[0]).toBe("gpt-4o-mini");
      fireEvent.click(pinButton("gpt-4o-mini"));
      expect(shownModels()).toEqual([
        "acme-llama-70b",
        "gpt-4o",
        "team-model",
        "claude-sonnet-4-5",
        "gpt-4o-mini",
      ]);
    });

    it("keeps pinned rows first when the sort flips", () => {
      renderTab(ADMIN);

      fireEvent.click(pinButton("gpt-4o"));
      sortByModel();

      expect(shownModels().slice(0, 2)).toEqual(["gpt-4o", "team-model"]);
    });

    it("leaves out a pinned row that the search doesn't match", async () => {
      renderTab(ADMIN);

      fireEvent.click(pinButton("gpt-4o"));
      fireEvent.change(
        screen.getByPlaceholderText("Search models or providers"),
        {
          target: { value: "sonnet" },
        },
      );

      await waitFor(() =>
        expect(shownModels()).toEqual(["team-model", "claude-sonnet-4-5"]),
      );
    });

    it("pins the open model from the drawer header", () => {
      renderTab(ADMIN);

      openRow("gpt-4o-mini");
      fireEvent.click(screen.getByRole("button", { name: "Pin to the top" }));

      expect(screen.getByRole("button", { name: "Unpin" })).toHaveAttribute(
        "aria-pressed",
        "true",
      );

      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

      expect(shownModels()[0]).toBe("gpt-4o-mini");
    });
  });

  describe("row actions", () => {
    const rowAction = (model: string, name: RegExp) =>
      within(rowOf(model)).queryByRole("button", { name });
    const sentModels = () =>
      sentRows().map((row: { model: string }) => row.model);

    it("deletes a custom model after confirming", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(rowAction("acme-llama-70b", /^Delete/)!);
      fireEvent.click(
        await screen.findByRole("button", { name: "Delete model" }),
      );

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.calls[0][0].dryRun).toBe(true);
      expect(sentModels()).toEqual(["gpt-4o", "team-model"]);
      expect(screen.queryByLabelText("Model name")).toBeNull();
    });

    it("says deleting an alias named like a built-in model brings the built-in price back", async () => {
      const shadowing = {
        id: "row-9",
        model: "gpt-4o",
        provider: "openai",
        kind: "alias" as const,
        alias_of: { model: "gpt-4o-mini", provider: "openai" },
      };
      catalogState.current = catalogOf(3, [
        {
          ...aliasEntry(shadowing),
          mode: "chat",
          built_in: defaultEntry("gpt-4o", "openai", GPT_4O_BUILT_IN).built_in,
        },
      ]);
      renderTab(ADMIN);

      fireEvent.click(rowAction("gpt-4o", /^Delete/)!);

      expect(
        await screen.findByText(/use Opik's built-in price for this model/),
      ).toBeVisible();
      expect(screen.queryByText(/won't have a price/)).toBeNull();
    });

    it("names the alias that blocks deleting a model from its row", async () => {
      mutateAsync.mockRejectedValue({
        response: {
          status: 422,
          data: {
            errors: [
              {
                row: 1,
                field: "alias_of",
                code: "alias_target_unpriced",
                message:
                  "Neither the built-in prices nor these rows price 'acme-llama-70b' on any provider",
              },
            ],
            warnings: [],
          },
        },
      });
      catalogState.current = CATALOG_WITH_ALIAS_OF_ACME;
      renderTab(ADMIN);

      fireEvent.click(rowAction("acme-llama-70b", /^Delete/)!);
      fireEvent.click(
        await screen.findByRole("button", { name: "Delete model" }),
      );

      await waitFor(() =>
        expect(toast).toHaveBeenCalledWith(
          expect.objectContaining({
            title: "Prices not saved",
            description:
              "team-model on gateway is priced like acme-llama-70b. Delete or change that alias first.",
          }),
        ),
      );
      expect(mutateAsync).toHaveBeenCalledTimes(1);
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(true);
    });

    it("restores the defaults of an override from its row", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(rowAction("gpt-4o", /^Restore all defaults/)!);
      fireEvent.click(
        await screen.findByRole("button", { name: "Restore all defaults" }),
      );

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentModels()).toEqual(["acme-llama-70b", "team-model"]);
    });

    it("says restoring an override's defaults removes its custom rates too", async () => {
      catalogState.current = catalogOfList({
        ...LIST,
        custom_rates_enabled: true,
        rows: [
          {
            ...LIST.rows[0],
            custom_rates: [{ field_key: "audio_input_tokens", rate: "40" }],
          },
          ...LIST.rows.slice(1),
        ],
      });
      renderTab(ADMIN);

      fireEvent.click(rowAction("gpt-4o", /^Restore all defaults/)!);

      expect(
        await screen.findByText(
          "Spans saved after this use Opik's built-in price for this model. Its custom rates are removed too. Spans already saved keep their cost.",
        ),
      ).toBeVisible();
    });

    it("shows an override of a prefixed built-in as one row that goes back to the built-in price", async () => {
      catalogState.current = catalogOf(3, [
        ...CATALOG.entries.slice(0, 3),
        overrideEntry(
          {
            id: "row-4",
            model: "gpt-4.1-mini",
            provider: "azure",
            kind: "fixed",
            input_price: "0.3",
          },
          { input_price: "0.4", output_price: "1.6" },
          { input_price: "0.3", output_price: "1.6" },
        ),
      ]);
      renderTab(ADMIN);

      expect(screen.queryByText("azure/gpt-4.1-mini")).toBeNull();
      expect(rowOf("gpt-4.1-mini")).toHaveTextContent("Custom");
      expect(rowOf("gpt-4.1-mini")).toHaveTextContent("$1.60");

      fireEvent.click(rowAction("gpt-4.1-mini", /^Restore all defaults/)!);

      expect(
        await screen.findByText(/use Opik's built-in price for this model/),
      ).toBeVisible();
      expect(screen.queryByText(/won't have a price/)).toBeNull();
    });

    it("lists a row that only carries custom rates, while they are off, as the default its spans pay", () => {
      const ratesOnly = {
        id: "row-5",
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed" as const,
      };
      catalogState.current = catalogOf(3, [
        {
          ...defaultEntry("gpt-4o", "openai", GPT_4O_BUILT_IN),
          row: ratesOnly,
        },
        ...CATALOG.entries.slice(1, 3),
      ]);
      renderTab(ADMIN);

      expect(within(rowOf("gpt-4o")).getByText("Opik")).toBeVisible();
      expect(rowAction("gpt-4o", /^(Delete|Restore)/)).toBeNull();

      openRow("gpt-4o");
      const drawer = screen.getByRole("dialog");
      expect(within(drawer).getAllByText("Opik").length).toBeGreaterThan(0);
      expect(within(drawer).queryByText("Custom")).toBeNull();
      expect(
        within(drawer).queryByRole("button", { name: /Restore all defaults/ }),
      ).toBeNull();
    });

    it("offers no row action for built-in prices or to read-only users", () => {
      const { unmount } = renderTab(ADMIN);

      expect(rowAction("gpt-4o-mini", /^(Delete|Restore)/)).toBeNull();

      unmount();
      renderTab({ canEdit: false, isPending: false, organizationName: "Acme" });

      expect(rowAction("acme-llama-70b", /^Delete/)).toBeNull();
    });
  });

  describe("stepping through models", () => {
    const drawerTitle = () =>
      screen.getByRole("dialog").querySelector("h2")?.textContent;

    it("opens the next and previous model in the same drawer", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(screen.getByRole("button", { name: /^Next/ }));

      expect(drawerTitle()).toBe("team-model");

      fireEvent.click(screen.getByRole("button", { name: /^Previous/ }));

      expect(drawerTitle()).toBe("gpt-4o");
    });

    it("follows the on-screen order of pinned rows", () => {
      renderTab(ADMIN);

      fireEvent.click(pinButton("team-model"));
      fireEvent.click(pinButton("gpt-4o"));
      expect(shownModels().slice(0, 2)).toEqual(["team-model", "gpt-4o"]);

      openRow("team-model");
      fireEvent.click(screen.getByRole("button", { name: /^Next/ }));

      expect(drawerTitle()).toBe("gpt-4o");
    });

    it("can't step past the first row of the page", () => {
      renderTab(ADMIN);

      openRow("acme-llama-70b");

      expect(screen.getByRole("button", { name: /^Previous/ })).toBeDisabled();
      expect(screen.getByRole("button", { name: /^Next/ })).toBeEnabled();
    });

    it("asks before leaving unsaved edits for the next model", async () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "3" } });
      fireEvent.click(screen.getByRole("button", { name: /^Next/ }));

      fireEvent.click(await screen.findByRole("button", { name: "Discard" }));

      await waitFor(() => expect(drawerTitle()).toBe("team-model"));
    });

    it("steps to the next model with the K key", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.keyDown(document.body, { key: "k", code: "KeyK" });

      expect(drawerTitle()).toBe("team-model");
    });
  });

  describe("editing one model", () => {
    it("offers own price or alias only when adding a model", () => {
      const { unmount } = renderTab(ADMIN);

      openRow("acme-llama-70b");
      expect(
        screen.queryByRole("radio", { name: "Copy from existing model" }),
      ).toBeNull();

      unmount();
      renderTab(ADMIN);
      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));

      expect(screen.getByRole("radio", { name: "Set prices" })).toBeChecked();
      expect(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      ).toBeInTheDocument();
    });

    it("titles a new model the same whichever way it is priced", () => {
      renderTab(ADMIN);
      const title = () =>
        screen.getByRole("dialog").querySelector("h2")?.textContent;

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      expect(title()).toBe("New model");

      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      expect(title()).toBe("New model");
    });

    it("leaves the cost formula and the note about existing spans to the docs", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(
        screen.queryByRole("button", { name: "How the cost is calculated" }),
      ).toBeNull();
      expect(screen.queryByText(/New prices apply to new spans/)).toBeNull();
    });

    it("names the provider, with its logo when the app has one", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      const known = within(screen.getByRole("dialog")).getByText("Provider:");
      expect(known).toHaveTextContent(/^Provider:\s*openai$/);
      expect(known.querySelector("svg")).not.toBeNull();

      openRow("team-model");
      const unknown = within(screen.getByRole("dialog")).getByText("Provider:");
      expect(unknown).toHaveTextContent(/^Provider:\s*gateway$/);
      expect(unknown.querySelector("svg")).toBeNull();
    });

    it("keeps focus in the alias fields when their list first opens", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const alias = screen.getByRole("radio", {
        name: "Copy from existing model",
      });
      act(() => alias.focus());
      fireEvent.click(alias);
      const onProvider = screen.getByLabelText("Copy from Provider");
      act(() => onProvider.focus());

      expect(
        await screen.findByRole("option", { name: "openai" }),
      ).toBeInTheDocument();
      expect(onProvider).toHaveFocus();
    });

    it("doesn't save a free row's cache price", async () => {
      catalogState.current = catalogOf(3, [
        overrideEntry(
          { ...LIST.rows[0], input_price: "0", output_price: "0" },
          GPT_4O_BUILT_IN,
          { input_price: "0", output_price: "0", cache_read_price: "0" },
        ),
        ACME_ENTRY,
        TEAM_MODEL_ENTRY,
      ]);
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(priceInput("Cache read")).toHaveValue("0");

      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Free for the pilot" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows()[0]).toEqual({
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "0",
        output_price: "0",
        note: "Free for the pilot",
      });
    });

    it("keeps a free row's saved cache price when only the note changes", async () => {
      catalogState.current = catalogOf(3, [
        overrideEntry(
          {
            ...LIST.rows[0],
            input_price: "0",
            output_price: "0",
            cache_read_price: "1.25",
          },
          GPT_4O_BUILT_IN,
          { input_price: "0", output_price: "0", cache_read_price: "1.25" },
        ),
        ACME_ENTRY,
        TEAM_MODEL_ENTRY,
      ]);
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(priceInput("Cache read")).toHaveValue("1.25");
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Free for the pilot" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows()[0]).toMatchObject({
        input_price: "0",
        output_price: "0",
        cache_read_price: "1.25",
      });
    });

    it("saves a note on a free row whose cache prices were saved as 0", async () => {
      catalogState.current = catalogOf(3, [
        overrideEntry(
          {
            ...LIST.rows[0],
            input_price: "0",
            output_price: "0",
            cache_read_price: "0",
            cache_write_price: "0",
          },
          GPT_4O_BUILT_IN,
          {
            input_price: "0",
            output_price: "0",
            cache_read_price: "0",
            cache_write_price: "0",
          },
        ),
        ACME_ENTRY,
        TEAM_MODEL_ENTRY,
      ]);
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Free for the pilot" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(screen.queryByText(/Must be above 0/)).toBeNull();
      expect(sentRows()[0]).toEqual({
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "0",
        output_price: "0",
        cache_read_price: "0",
        cache_write_price: "0",
        note: "Free for the pilot",
      });
    });

    it("still refuses a cache price of 0 on a row whose input isn't free", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Cache read"), { target: { value: "0" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        screen.getByText(
          "Must be above 0. Leave it empty to use the built-in cache price",
        ),
      ).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("can give a free row the built-in cache price back", () => {
      catalogState.current = catalogOf(3, [
        overrideEntry(
          { ...LIST.rows[0], input_price: "0", output_price: "0" },
          GPT_4O_BUILT_IN,
          { input_price: "0", output_price: "0", cache_read_price: "0" },
        ),
        ACME_ENTRY,
        TEAM_MODEL_ENTRY,
      ]);
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(
        screen.getByRole("button", {
          name: "Reset Cache read to the built-in price",
        }),
      );

      expect(priceInput("Cache read")).toHaveValue("1.25");
      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeEnabled();
    });

    it("makes a built-in model free without saving the cache price its box was filled with", async () => {
      catalogState.current = catalogOf(
        3,
        [ACME_ENTRY, TEAM_MODEL_ENTRY],
        [defaultEntry("gpt-4o", "openai", GPT_4O_BUILT_IN), ...DEFAULTS],
      );
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(priceInput("Cache read")).toHaveValue("1.25");
      fireEvent.change(priceInput("Input"), { target: { value: "0" } });
      fireEvent.change(priceInput("Output"), { target: { value: "0" } });

      expect(priceInput("Cache read")).toHaveValue("0");
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows().at(-1)).toEqual({
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "0",
        output_price: "0",
      });
    });

    it("adds no cache billing sentence to a new model, with or without a cache price", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      expect(screen.queryByText(/billed at the input price/)).toBeNull();

      fireEvent.click(screen.getByRole("button", { name: /Add price/ }));
      fireEvent.change(priceInput("Cache read"), { target: { value: "0.1" } });
      expect(screen.queryByText(/billed at the input price/)).toBeNull();
    });

    it("turns down a cache price of 0, saying what an empty one means", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Cache read"), { target: { value: "0" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
      expect(priceLine("Cache read")).toHaveTextContent(
        "Must be above 0. Leave it empty to use the built-in cache price",
      );

      openRow("acme-llama-70b");
      fireEvent.click(screen.getByRole("button", { name: /Add price/ }));
      fireEvent.change(priceInput("Cache read"), { target: { value: "0" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
      expect(priceLine("Cache read")).toHaveTextContent(
        "Must be above 0. Leave it empty for no cache price",
      );
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("says what an empty provider means in its placeholder instead of listing it", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const provider = screen.getByLabelText("Provider");
      expect(provider).toHaveAttribute("placeholder", "Any provider");
      fireEvent.focus(provider);
      expect(
        await screen.findByRole("option", { name: "openai" }),
      ).toBeInTheDocument();
      expect(screen.queryByRole("option", { name: "Any provider" })).toBeNull();
      expect(screen.queryByText("Empty = any provider")).toBeNull();
      fireEvent.keyDown(provider, { key: "Escape" });

      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      const onProvider = screen.getByLabelText("Copy from Provider");
      expect(onProvider).toHaveAttribute("placeholder", "Span's own provider");
      fireEvent.focus(onProvider);
      expect(
        await screen.findByRole("option", { name: "openai" }),
      ).toBeInTheDocument();
      expect(
        screen.queryByRole("option", { name: "Span's own provider" }),
      ).toBeNull();
      expect(screen.queryByText("Empty = the span's own provider")).toBeNull();
    });

    it("suggests model names for the chosen provider and keeps a new one", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.click(await screen.findByRole("option", { name: "openai" }));
      const modelName = screen.getByLabelText("Model name");
      fireEvent.focus(modelName);
      expect(
        await screen.findByRole("option", { name: "gpt-4o-mini" }),
      ).toBeInTheDocument();
      expect(
        screen.queryByRole("option", { name: "claude-sonnet-4-5" }),
      ).toBeNull();

      fireEvent.keyDown(modelName, { key: "a" });
      fireEvent.change(modelName, { target: { value: "acme-finetune-v3" } });
      expect(
        await screen.findByText(
          "Not in the list. Will be saved as a custom model.",
        ),
      ).toBeInTheDocument();
    });

    it("treats a new model with a built-in price as an override of it", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.focus(screen.getByLabelText("Provider"));
      fireEvent.click(await screen.findByRole("option", { name: "openai" }));
      typeModelName("gpt-4o-mini");

      expect(screen.getByText(/Empty = built-in price\./)).toBeVisible();
      expect(priceLine("Input")).toHaveTextContent(
        "= 0.00000015 / tok (built-in)",
      );

      typeModelName("acme-finetune-v3");
      expect(screen.getByText(/Empty = no price/)).toBeVisible();
      expect(priceLine("Input")).toHaveTextContent("= no price");
    });

    it("treats a new model as an override of a built-in price another row prices", async () => {
      const anyProviderMini = {
        id: "row-9",
        model: "gpt-4o-mini",
        provider: "",
        kind: "fixed" as const,
        input_price: "0.1",
        output_price: "0.4",
      };
      const mini = defaultEntry("gpt-4o-mini", "openai", GPT_4O_MINI_BUILT_IN);
      catalogState.current = catalogOf(
        3,
        [customEntry(anyProviderMini)],
        [
          {
            ...mini,
            prices: customEntry(anyProviderMini).prices,
            priced_by: { model: "gpt-4o-mini", provider: "" },
          },
        ],
      );
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.focus(screen.getByLabelText("Provider"));
      fireEvent.click(await screen.findByRole("option", { name: "openai" }));
      typeModelName("gpt-4o-mini");

      expect(screen.getByText(/Empty = built-in price\./)).toBeVisible();
      expect(priceLine("Input")).toHaveTextContent(
        "= 0.00000015 / tok (built-in)",
      );
    });

    it("fills in the provider of a picked model that only one provider prices", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const modelName = screen.getByLabelText("Model name");
      fireEvent.focus(modelName);
      fireEvent.click(
        await screen.findByRole("option", { name: "gpt-4o-mini" }),
      );

      expect(modelName).toHaveValue("gpt-4o-mini");
      expect(screen.getByLabelText("Provider")).toHaveValue("openai");
    });

    it("keeps the focus in Model name when a pick fills in the provider", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const modelName = screen.getByLabelText("Model name");
      act(() => modelName.focus());
      fireEvent.focus(modelName);
      fireEvent.click(
        await screen.findByRole("option", { name: "gpt-4o-mini" }),
      );
      await act(() => new Promise((resolve) => setTimeout(resolve, 0)));

      expect(screen.getByLabelText("Provider")).toHaveValue("openai");
      expect(modelName).toHaveFocus();
      expect(screen.queryByRole("option", { name: "openai" })).toBeNull();
    });

    it("leaves the provider empty for a picked model that several providers price", async () => {
      catalogState.current = catalogOf(3, CATALOG.entries.slice(0, 3), [
        ...DEFAULTS,
        defaultEntry("gpt-4o-mini", "azure", GPT_4O_MINI_BUILT_IN),
      ]);
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const modelName = screen.getByLabelText("Model name");
      fireEvent.focus(modelName);
      fireEvent.click(
        await screen.findByRole("option", { name: "gpt-4o-mini" }),
      );

      expect(modelName).toHaveValue("gpt-4o-mini");
      expect(screen.getByLabelText("Provider")).toHaveValue("");
    });

    it("leaves the provider alone when a model name is typed", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      typeModelName("gpt-4o-mini");

      expect(screen.getByLabelText("Provider")).toHaveValue("");
    });

    it("keeps the span's own provider when an alias target is picked, even one that only one provider prices", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      const pricedLike = screen.getByLabelText("Copy from Model");
      fireEvent.focus(pricedLike);
      fireEvent.click(
        await screen.findByRole("option", { name: "gpt-4o-mini" }),
      );

      expect(pricedLike).toHaveValue("gpt-4o-mini");
      expect(screen.getByLabelText("Copy from Provider")).toHaveValue("");
    });

    it("says an unlisted alias target is checked for a price", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      const pricedLike = screen.getByLabelText("Copy from Model");
      fireEvent.focus(pricedLike);
      fireEvent.keyDown(pricedLike, { key: "z" });
      fireEvent.change(pricedLike, { target: { value: "zzz-unknown" } });

      expect(
        await screen.findByText(
          "Not in the list. Saving checks that this model has a price.",
        ),
      ).toBeInTheDocument();
    });

    it("suggests models to alias, narrowed to the chosen provider", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      const pricedLike = screen.getByLabelText("Copy from Model");
      fireEvent.focus(pricedLike);
      expect(
        await screen.findByRole("option", { name: "gpt-4o" }),
      ).toBeInTheDocument();
      expect(
        screen.getByRole("option", { name: "claude-sonnet-4-5" }),
      ).toBeInTheDocument();

      const onProvider = screen.getByLabelText("Copy from Provider");
      fireEvent.focus(onProvider);
      fireEvent.click(await screen.findByRole("option", { name: "anthropic" }));
      fireEvent.focus(pricedLike);
      await waitFor(() =>
        expect(screen.queryByRole("option", { name: "gpt-4o" })).toBeNull(),
      );
      expect(
        screen.getByRole("option", { name: "claude-sonnet-4-5" }),
      ).toBeInTheDocument();
    });

    it("suggests no names for a new alias's own name, only for the model it is priced like", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      const modelName = screen.getByLabelText("Model name");
      fireEvent.focus(modelName);
      fireEvent.change(modelName, { target: { value: "gpt" } });

      expect(modelName).toHaveValue("gpt");
      expect(screen.queryAllByRole("option")).toHaveLength(0);
      expect(
        screen.queryByText("Not in the list. Will be saved as a custom model."),
      ).toBeNull();

      const pricedLike = screen.getByLabelText("Copy from Model");
      fireEvent.focus(pricedLike);
      expect(
        await screen.findByRole("option", { name: "gpt-4o" }),
      ).toBeInTheDocument();
    });

    it("suggests names again after switching back to its own price", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      fireEvent.change(screen.getByLabelText("Model name"), {
        target: { value: "gpt-4o" },
      });
      fireEvent.click(screen.getByRole("radio", { name: "Set prices" }));

      const modelName = screen.getByLabelText("Model name");
      expect(modelName).toHaveValue("gpt-4o");
      fireEvent.focus(modelName);
      expect(
        await screen.findByRole("option", { name: "gpt-4o-mini" }),
      ).toBeInTheDocument();
    });

    it("saves a new alias under the name typed for it", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      fireEvent.change(screen.getByLabelText("Model name"), {
        target: { value: "team-gpt" },
      });
      const pricedLike = screen.getByLabelText("Copy from Model");
      fireEvent.focus(pricedLike);
      fireEvent.click(await screen.findByRole("option", { name: "gpt-4o" }));
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows()).toContainEqual(
        expect.objectContaining({
          model: "team-gpt",
          kind: "alias",
          alias_of: { model: "gpt-4o", provider: "" },
        }),
      );
    });

    describe("copying another model", () => {
      const startCopy = async (name: string, provider?: string) => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        renderTab(ADMIN);
        fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
        if (provider) {
          fireEvent.focus(screen.getByLabelText("Provider"));
          fireEvent.click(
            await screen.findByRole("option", { name: provider }),
          );
        }
        fireEvent.click(
          screen.getByRole("radio", { name: "Copy from existing model" }),
        );
        typeModelName(name);
      };
      // The box hands typed text on when it loses focus.
      const typeInto = (input: HTMLElement, value: string) => {
        fireEvent.focus(input);
        fireEvent.change(input, { target: { value } });
        fireEvent.blur(input);
      };
      const pickSource = async (model: string, provider?: string) => {
        if (provider) {
          fireEvent.focus(screen.getByLabelText("Copy from Provider"));
          fireEvent.click(
            await screen.findByRole("option", { name: provider }),
          );
        }
        const source = screen.getByLabelText("Copy from Model");
        fireEvent.focus(source);
        fireEvent.click(await screen.findByRole("option", { name: model }));
        fireEvent.blur(source);
      };

      it("shows the picked model's prices and saves an alias while they are left as they are", async () => {
        await startCopy("team-gpt");
        expect(
          screen.queryByRole("textbox", { name: /price per 1M tokens/ }),
        ).toBeNull();

        await pickSource("gpt-4o");
        expect(priceInput("Input")).toHaveValue("2");
        expect(priceInput("Output")).toHaveValue("10");
        expect(priceInput("Cache read")).toHaveValue("1.25");
        fireEvent.click(screen.getByRole("button", { name: "Add model" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        const saved = sentRows().find(
          (row: { model: string }) => row.model === "team-gpt",
        );
        expect(saved).toEqual({
          model: "team-gpt",
          provider: "",
          kind: "alias",
          alias_of: { model: "gpt-4o", provider: "" },
        });
      });

      it("saves an edited copy as an override when Opik prices the name", async () => {
        await startCopy("gpt-4o-mini", "openai");
        await pickSource("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "1.5" } });
        fireEvent.click(screen.getByRole("button", { name: "Add model" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        const saved = sentRows().find(
          (row: { model: string }) => row.model === "gpt-4o-mini",
        );
        expect(saved).toMatchObject({
          provider: "openai",
          kind: "fixed",
          input_price: "1.5",
          output_price: "10",
        });
        expect(saved).not.toHaveProperty("alias_of");
      });

      it("saves an edited copy as a custom model when Opik has no price for the name", async () => {
        await startCopy("acme-finetune-v3");
        await pickSource("gpt-4o");
        fireEvent.change(priceInput("Output"), { target: { value: "12" } });
        fireEvent.click(screen.getByRole("button", { name: "Add model" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(
          sentRows().find(
            (row: { model: string }) => row.model === "acme-finetune-v3",
          ),
        ).toEqual({
          model: "acme-finetune-v3",
          provider: "",
          kind: "fixed",
          input_price: "2",
          output_price: "12",
          cache_read_price: "1.25",
        });
      });

      it("fills in the prices again when another model is picked", async () => {
        await startCopy("team-gpt");
        await pickSource("gpt-4o", "openai");
        fireEvent.change(priceInput("Input"), { target: { value: "5" } });

        const source = screen.getByLabelText("Copy from Model");
        fireEvent.keyDown(source, { key: "-" });
        fireEvent.change(source, { target: { value: "gpt-4o-mini" } });
        fireEvent.click(
          await screen.findByRole("option", { name: "gpt-4o-mini" }),
        );
        expect(priceInput("Input")).toHaveValue("0.15");
        expect(priceInput("Output")).toHaveValue("0.6");
        expect(
          screen.queryByRole("textbox", {
            name: "Cache read price per 1M tokens",
          }),
        ).toBeNull();
      });

      it("keeps the model to copy, and a price typed over, while a letter of its provider is fixed", async () => {
        await startCopy("team-gpt");
        await pickSource("gpt-4o", "openai");
        fireEvent.change(priceInput("Output"), { target: { value: "12" } });

        const sourceProvider = screen.getByLabelText("Copy from Provider");
        typeInto(sourceProvider, "opena");
        expect(screen.getByLabelText("Copy from Model")).toHaveValue("gpt-4o");
        expect(
          screen.queryByRole("textbox", { name: /price per 1M tokens/ }),
        ).toBeNull();
        typeInto(sourceProvider, "openai");

        expect(screen.getByLabelText("Copy from Model")).toHaveValue("gpt-4o");
        expect(priceInput("Input")).toHaveValue("2");
        expect(priceInput("Output")).toHaveValue("12");
      });

      it("keeps a price typed over a copy while the model's own provider is typed", async () => {
        await startCopy("team-gpt");
        await pickSource("gpt-4o", "openai");
        fireEvent.change(priceInput("Output"), { target: { value: "12" } });

        const [ownProvider] = screen.getAllByLabelText("Provider");
        typeInto(ownProvider, "acme");

        expect(ownProvider).toHaveValue("acme");
        expect(priceInput("Output")).toHaveValue("12");
      });

      it("keeps the model to copy when a provider that prices it is picked after it", async () => {
        await startCopy("team-gpt");
        await pickSource("gpt-4o");

        const sourceProvider = screen.getByLabelText("Copy from Provider");
        fireEvent.keyDown(sourceProvider, { key: "o" });
        fireEvent.change(sourceProvider, { target: { value: "openai" } });
        fireEvent.click(await screen.findByRole("option", { name: "openai" }));

        expect(screen.getByLabelText("Copy from Model")).toHaveValue("gpt-4o");
        expect(priceInput("Input")).toHaveValue("2");
      });

      it("clears the model to copy and its prices when a provider that doesn't price it is picked", async () => {
        await startCopy("team-gpt");
        await pickSource("gpt-4o", "openai");
        expect(priceInput("Input")).toHaveValue("2");

        const sourceProvider = screen.getByLabelText("Copy from Provider");
        fireEvent.keyDown(sourceProvider, { key: "a" });
        fireEvent.change(sourceProvider, { target: { value: "anthropic" } });
        fireEvent.click(
          await screen.findByRole("option", { name: "anthropic" }),
        );

        expect(sourceProvider).toHaveValue("anthropic");
        expect(screen.getByLabelText("Copy from Model")).toHaveValue("");
        expect(
          screen.queryByRole("textbox", { name: /price per 1M tokens/ }),
        ).toBeNull();
        expect(screen.queryByText(/Neither the built-in prices/)).toBeNull();
      });

      it("keeps a copied cache price when the input is edited on a name Opik prices", async () => {
        catalogState.current = catalogOf(3, CATALOG.entries.slice(0, 3), [
          ...DEFAULTS,
          defaultEntry("gpt-4.1", "openai", {
            input_price: "2",
            output_price: "8",
            cache_read_price: "0.5",
          }),
        ]);
        await startCopy("gpt-4.1", "openai");
        await pickSource("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "3" } });
        fireEvent.change(priceInput("Input"), { target: { value: "3.5" } });

        expect(priceInput("Cache read")).toHaveValue("1.25");
        fireEvent.click(screen.getByRole("button", { name: "Add model" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(
          sentRows().find((row: { model: string }) => row.model === "gpt-4.1"),
        ).toMatchObject({
          kind: "fixed",
          input_price: "3.5",
          output_price: "10",
          cache_read_price: "1.25",
        });
      });

      it("takes the copied model's new prices while the drawer is open, keeping the ones edited", async () => {
        const { rerender } = await (async () => {
          mutateAsync.mockImplementation(async ({ dryRun }) =>
            replaceResult(dryRun),
          );
          const view = renderTab(ADMIN);
          fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
          fireEvent.click(
            screen.getByRole("radio", { name: "Copy from existing model" }),
          );
          typeModelName("team-gpt");
          return view;
        })();
        await pickSource("gpt-4o", "openai");
        fireEvent.change(priceInput("Output"), { target: { value: "12" } });

        catalogState.current = catalogOf(4, [
          overrideEntry(
            { ...LIST.rows[0], input_price: "2.2" },
            GPT_4O_BUILT_IN,
            { ...GPT_4O_BUILT_IN, input_price: "2.2" },
          ),
          ...CATALOG.entries.slice(1, 3),
        ]);
        rerender(tabTree(ADMIN));

        expect(priceInput("Input")).toHaveValue("2.2");
        expect(priceInput("Output")).toHaveValue("12");
      });

      it("opens an alias with the prices it follows, and saves an edit to them as the model's own", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        renderTab(ADMIN);

        openRow("team-model");
        expect(screen.getByLabelText("Copy from Model")).toHaveValue(
          "claude-sonnet-4-5",
        );
        expect(priceInput("Input")).toHaveValue("3");
        expect(priceInput("Output")).toHaveValue("15");
        expect(
          screen.getByRole("button", { name: "Save changes" }),
        ).toBeDisabled();

        fireEvent.change(priceInput("Output"), { target: { value: "14" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(
          sentRows().find(
            (row: { model: string }) => row.model === "team-model",
          ),
        ).toEqual({
          model: "team-model",
          provider: "gateway",
          kind: "fixed",
          input_price: "3",
          output_price: "14",
        });
      });
    });

    it("suggests known providers and keeps a typed custom one", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.change(provider, { target: { value: "open" } });
      fireEvent.click(await screen.findByRole("option", { name: "openai" }));
      expect(provider).toHaveValue("openai");

      fireEvent.keyDown(provider, { key: "m" });
      fireEvent.change(provider, { target: { value: "my-gateway" } });
      expect(
        await screen.findByText(/Will be saved as a custom provider/),
      ).toBeInTheDocument();
      expect(provider).toHaveValue("my-gateway");
    });

    it("shows no type or provider tags while adding a new model", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.change(screen.getByLabelText("Provider"), {
        target: { value: "acme" },
      });

      const drawer = screen.getByRole("dialog");
      const visible = { ignore: "script, style, .sr-only *" };
      expect(within(drawer).queryByText("Custom", visible)).toBeNull();
      expect(
        within(drawer).queryByText("acme", { exact: true, ...visible }),
      ).toBeNull();
    });

    it("closes on the first Escape from the first focused control", async () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(screen.getByRole("button", { name: "Close" })).toHaveFocus();
      fireEvent.keyDown(document.activeElement!, { key: "Escape" });

      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    });

    it("gives focus back to Add model once the drawer closes", async () => {
      renderTab(ADMIN);

      const addModel = screen.getByRole("button", { name: /Add model/ });
      addModel.focus();
      fireEvent.click(addModel);
      expect(addModel).not.toHaveFocus();
      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

      await waitFor(() => expect(addModel).toHaveFocus());
    });

    it("asks before throwing away unsaved edits", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
      fireEvent.click(screen.getByRole("button", { name: "Keep editing" }));

      expect(priceInput("Input")).toHaveValue("1.9");

      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
      fireEvent.click(screen.getByRole("button", { name: "Discard" }));

      expect(screen.queryByRole("button", { name: "Save changes" })).toBeNull();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("closes on a click outside", async () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      await clickOutside();

      await waitFor(() =>
        expect(
          screen.queryByRole("button", { name: "Save changes" }),
        ).toBeNull(),
      );
    });

    it("asks before a click outside throws away unsaved edits", async () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      await clickOutside();

      fireEvent.click(
        await screen.findByRole("button", { name: "Keep editing" }),
      );

      expect(priceInput("Input")).toHaveValue("1.9");
    });

    it("closes at once when nothing was edited", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

      expect(screen.queryByText("Discard your changes?")).toBeNull();
      expect(screen.queryByRole("button", { name: "Save changes" })).toBeNull();
    });

    it("asks before removing a custom model", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      fireEvent.click(screen.getByRole("button", { name: /Delete model/ }));

      expect(mutateAsync).not.toHaveBeenCalled();
      fireEvent.click(
        within(
          screen.getByRole("dialog", { name: "Delete acme-llama-70b" }),
        ).getByRole("button", { name: "Delete model" }),
      );

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows().map((row: { model: string }) => row.model)).toEqual([
        "gpt-4o",
        "team-model",
      ]);
    });

    it("previews, then saves only the fields that differ from the built-in price", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.calls[0][0].dryRun).toBe(true);
      expect(mutateAsync).toHaveBeenLastCalledWith({
        dryRun: false,
        request: {
          expected_version: 3,
          rows: [
            {
              model: "gpt-4o",
              provider: "openai",
              kind: "fixed",
              input_price: "1.9",
              note: "Contract rate",
            },
            {
              model: "acme-llama-70b",
              provider: "",
              kind: "fixed",
              input_price: "0.6",
              output_price: "0.6",
            },
            {
              model: "team-model",
              provider: "gateway",
              kind: "alias",
              alias_of: { model: "claude-sonnet-4-5", provider: "anthropic" },
            },
          ],
        },
      });
      await waitFor(() =>
        expect(
          screen.queryByRole("button", { name: "Save changes" }),
        ).toBeNull(),
      );
    });

    it("removes the organization row when all defaults are restored", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(
        screen.getByRole("button", { name: /Restore all defaults/ }),
      );

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows().map((row: { model: string }) => row.model)).toEqual([
        "acme-llama-70b",
        "team-model",
      ]);
    });

    it("can't save a built-in model left unchanged", () => {
      renderTab(ADMIN);

      openRow("gpt-4o-mini");

      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();
    });

    it("can't save a model whose prices only look different", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      const saveButton = screen.getByRole("button", { name: "Save changes" });
      expect(saveButton).toBeDisabled();

      fireEvent.change(priceInput("Input"), { target: { value: "2.00" } });
      expect(saveButton).toBeDisabled();

      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      expect(saveButton).toBeEnabled();
    });

    it("removes an override, note and all, once every price is back on the built-in one", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(
        screen.getByRole("button", {
          name: "Reset Input to the built-in price",
        }),
      );
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
      expect(sentRows().map((row: { model: string }) => row.model)).toEqual([
        "acme-llama-70b",
        "team-model",
      ]);
    });

    it("can't save only a note on a built-in model", () => {
      renderTab(ADMIN);

      openRow("gpt-4o-mini");
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Checked with the vendor" },
      });

      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeDisabled();
    });

    it("asks for a price when a new model of a built-in price has only a note", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.change(provider, { target: { value: "openai" } });
      fireEvent.blur(provider);
      typeModelName("gpt-4o-mini");
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Checked with the vendor" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      expect(screen.getByText("Set at least one price")).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    describe("a price that looks per token", () => {
      const PER_TOKEN = "0.0000025";
      const popup = () =>
        screen.queryByRole("dialog", { name: "Possibly per token?" });

      it("is flagged once the field loses focus and converts to per 1M on request", async () => {
        renderTab(ADMIN);

        openRow("gpt-4o-mini");
        fireEvent.change(priceInput("Input"), { target: { value: PER_TOKEN } });
        expect(
          screen.getByRole("button", { name: "Input: possibly per token" }),
        ).toBeVisible();
        expect(popup()).toBeNull();

        fireEvent.blur(priceInput("Input"));

        expect(await screen.findByText("$2.50 / 1M tok")).toBeVisible();
        fireEvent.click(
          within(popup()!).getByRole("button", { name: "Convert" }),
        );

        expect(priceInput("Input")).toHaveValue("2.5");
        expect(popup()).toBeNull();
        expect(
          screen.queryByRole("button", { name: "Input: possibly per token" }),
        ).toBeNull();
      });

      it("can be kept as typed, and the flag stays off for that value", async () => {
        renderTab(ADMIN);

        openRow("gpt-4o-mini");
        fireEvent.change(priceInput("Input"), { target: { value: PER_TOKEN } });
        fireEvent.click(
          screen.getByRole("button", { name: "Input: possibly per token" }),
        );
        fireEvent.click(
          within(
            await screen.findByRole("dialog", { name: "Possibly per token?" }),
          ).getByRole("button", { name: "Keep as is" }),
        );

        expect(priceInput("Input")).toHaveValue(PER_TOKEN);
        expect(popup()).toBeNull();
        expect(
          screen.queryByRole("button", { name: "Input: possibly per token" }),
        ).toBeNull();
        fireEvent.blur(priceInput("Input"));
        expect(popup()).toBeNull();
      });

      it("doesn't hold up the save", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        renderTab(ADMIN);

        openRow("gpt-4o-mini");
        fireEvent.change(priceInput("Input"), { target: { value: PER_TOKEN } });
        fireEvent.blur(priceInput("Input"));
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(sentRows().at(-1)).toMatchObject({
          model: "gpt-4o-mini",
          input_price: PER_TOKEN,
        });
      });

      it("holds up a price with no built-in one until it is kept, as nothing else checks it", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        renderTab(ADMIN);

        fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
        typeModelName("acme-finetune-v3");
        fireEvent.change(priceInput("Input"), { target: { value: PER_TOKEN } });
        fireEvent.click(screen.getByRole("button", { name: "Add model" }));

        expect(
          await screen.findByRole("dialog", { name: "Possibly per token?" }),
        ).toBeVisible();
        expect(mutateAsync).not.toHaveBeenCalled();

        fireEvent.click(
          within(popup()!).getByRole("button", { name: "Keep as is" }),
        );
        fireEvent.click(screen.getByRole("button", { name: "Add model" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(sentRows().at(-1)).toMatchObject({
          model: "acme-finetune-v3",
          input_price: PER_TOKEN,
        });
      });

      it("isn't flagged at $0", () => {
        renderTab(ADMIN);

        openRow("gpt-4o-mini");
        fireEvent.change(priceInput("Input"), { target: { value: "0" } });
        fireEvent.blur(priceInput("Input"));

        expect(
          screen.queryByRole("button", { name: "Input: possibly per token" }),
        ).toBeNull();
        expect(popup()).toBeNull();
      });
    });

    describe("a name_normalized warning", () => {
      const NAME_NOTES = [
        [
          "today's backend",
          "Saved as 'gpt-4o', the form spans are looked up in",
        ],
        [
          "the backend that keeps names as typed",
          "Matches spans whose model, without the part before its first '/', is 'gpt-4o'",
        ],
      ];
      const nameNote = (message: string) => ({
        row: 0,
        field: "model",
        code: "name_normalized",
        message,
      });

      it.each(NAME_NOTES)(
        "saves without asking to confirm it, with %s",
        async (_, message) => {
          mutateAsync.mockImplementation(async ({ dryRun }) =>
            replaceResult(dryRun, [nameNote(message)]),
          );
          renderTab(ADMIN);

          openRow("gpt-4o");
          fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
          fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

          await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
          expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
          expect(
            screen.queryByRole("button", { name: "Save anyway" }),
          ).toBeNull();
          await waitFor(() =>
            expect(toast).toHaveBeenCalledWith({
              description: "A new version is saved.",
            }),
          );
          expect(toast).toHaveBeenCalledTimes(1);
        },
      );

      it("shows it as a note next to a warning that does need confirming", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun, [
            nameNote(NAME_NOTES[1][1]),
            {
              row: 0,
              field: "input_price",
              code: "price_out_of_range",
              message: "Input changes by more than 50%",
            },
          ]),
        );
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "0.5" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        expect(
          await screen.findByRole("dialog", { name: "Check this price" }),
        ).toHaveTextContent("Input changes by more than 50%");
        expect(priceLine("Input")).not.toHaveTextContent("Matches spans");
        expect(screen.getByTestId("model-price-notes")).toHaveTextContent(
          NAME_NOTES[1][1],
        );
        expect(
          screen.getByRole("button", { name: "Save anyway" }),
        ).toBeVisible();

        fireEvent.click(screen.getByRole("button", { name: "Save anyway" }));

        await waitFor(() =>
          expect(toast).toHaveBeenCalledWith({
            description: "A new version is saved.",
          }),
        );
        expect(toast).toHaveBeenCalledTimes(1);
      });
    });

    it("asks before saving a model with warnings, then saves without another preview", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 0,
            field: "input_price",
            code: "big_change",
            message: "Input changes by more than 50%",
          },
          {
            row: 2,
            field: "provider",
            code: "no_built_in",
            message: "No built-in price is filed under 'gateway'",
          },
        ]),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "0.5" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        await screen.findByText("Input changes by more than 50%"),
      ).toBeVisible();
      expect(
        screen.queryByText("No built-in price is filed under 'gateway'"),
      ).toBeNull();
      expect(mutateAsync).toHaveBeenCalledTimes(1);

      fireEvent.click(screen.getByRole("button", { name: "Save anyway" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
    });

    it("stops a save on a price far from the saved one, then saves it on a second click", async () => {
      const farFromSaved =
        "Input price changed from 2 to 20 per 1M tokens, over 3 times the saved price";
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 0,
            field: "input_price",
            code: "far_from_saved",
            message: farFromSaved,
          },
        ]),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "20" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(await screen.findByText(farFromSaved)).toBeVisible();
      expect(mutateAsync).toHaveBeenCalledTimes(1);
      expect(mutateAsync.mock.calls[0][0].dryRun).toBe(true);

      fireEvent.click(screen.getByRole("button", { name: "Save anyway" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
    });

    describe("the per-token line under each price", () => {
      it("marks a price that comes from the built-in one", () => {
        renderTab(ADMIN);

        openRow("gpt-4o-mini");

        expect(priceLine("Input")).toHaveTextContent(
          "= 0.00000015 / tok (built-in)",
        );
      });

      it("marks the built-in price of an override's emptied field", () => {
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.change(priceInput("Output"), { target: { value: "" } });

        expect(priceLine("Output")).toHaveTextContent(
          "= 0.00001 / tok (built-in)",
        );
      });

      it("shows a typed price per token with no label", () => {
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });

        expect(priceLine("Input")).toHaveTextContent("= 0.0000019 / tok");
        expect(priceLine("Input")).not.toHaveTextContent("(built-in)");
      });

      it("says when a field of a custom model has no price", () => {
        renderTab(ADMIN);

        fireEvent.click(screen.getByRole("button", { name: /Add model/ }));

        expect(priceLine("Input")).toHaveTextContent("= no price");
      });

      it("gives its place to the field's error", async () => {
        mutateAsync.mockRejectedValue({
          response: {
            status: 422,
            data: {
              errors: [
                {
                  row: 0,
                  field: "input_price",
                  code: "price_too_high",
                  message: "input_price is over 100000 per 1M tokens",
                },
              ],
              warnings: [],
            },
          },
        });
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        expect(
          await within(priceLine("Input")).findByText(
            "input_price is over 100000 per 1M tokens",
          ),
        ).toBeVisible();
        expect(priceLine("Input")).not.toHaveTextContent("/ tok");
        expect(priceLine("Output")).toHaveTextContent("/ tok");
      });

      it("stays under the field while the field's warning opens next to it", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun, [
            {
              row: 0,
              field: "input_price",
              code: "price_out_of_range",
              message: "Input is far from the built-in price",
            },
          ]),
        );
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "0.5" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        expect(
          await screen.findByRole("dialog", { name: "Check this price" }),
        ).toHaveTextContent("Input is far from the built-in price");
        expect(priceLine("Input")).not.toHaveTextContent(
          "Input is far from the built-in price",
        );
        expect(priceLine("Input")).toHaveTextContent("/ tok");
      });
    });

    describe("a warning about one price", () => {
      const outOfRange = (message: string) => ({
        row: 0,
        field: "input_price",
        code: "price_out_of_range",
        message,
      });
      const FAR_FROM_BUILT_IN =
        "0.5 per 1M tokens is far from the built-in 2.5: prices are per 1M tokens, not per token";
      const ANOTHER = "Input is lower than the cache read price";

      const saveWithWarnings = async (warnings: object[]) => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun, warnings),
        );
        renderTab(ADMIN);
        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "0.5" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
        await screen.findByRole("button", { name: "Save anyway" });
      };

      const warningPopup = () =>
        screen.findByRole("dialog", { name: "Check this price" });

      it("opens next to its field with every one of them, not under it and not in the list to check", async () => {
        await saveWithWarnings([
          outOfRange(FAR_FROM_BUILT_IN),
          outOfRange(ANOTHER),
        ]);

        expect(await warningPopup()).toHaveTextContent(FAR_FROM_BUILT_IN);
        expect(await warningPopup()).toHaveTextContent(ANOTHER);
        expect(
          within(priceLine("Input")).getByRole("button", {
            name: "Input: check this price",
          }),
        ).toBeVisible();
        expect(within(priceLine("Input")).queryByText(ANOTHER)).toBeNull();
        expect(screen.queryByTestId("model-price-warnings")).toBeNull();
        expect(screen.queryByText("Check these before saving")).toBeNull();
      });

      it("puts the built-in price back with Use built-in", async () => {
        await saveWithWarnings([outOfRange(FAR_FROM_BUILT_IN)]);

        fireEvent.click(
          within(await warningPopup()).getByRole("button", {
            name: "Use built-in",
          }),
        );

        expect(priceInput("Input")).toHaveValue("2.5");
        await waitFor(() =>
          expect(
            screen.queryByRole("dialog", { name: "Check this price" }),
          ).toBeNull(),
        );
        expect(
          screen.getByRole("button", { name: "Save changes" }),
        ).toBeVisible();
      });

      it("offers Use built-in on a default being priced for the first time too", async () => {
        const afterTheSavedRows = { ...outOfRange(FAR_FROM_BUILT_IN), row: 3 };
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun, [afterTheSavedRows]),
        );
        renderTab(ADMIN);
        openRow("claude-sonnet-4-5");
        fireEvent.change(priceInput("Input"), { target: { value: "30" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        fireEvent.click(
          within(await warningPopup()).getByRole("button", {
            name: "Use built-in",
          }),
        );

        expect(priceInput("Input")).toHaveValue("3");
      });

      it("offers Convert, not Use built-in, for the built-in price typed per token", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun, [
            outOfRange(
              "0.0000025 per 1M tokens is far from the built-in 2.5: prices are per 1M tokens, not per token",
            ),
          ]),
        );
        renderTab(ADMIN);
        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), {
          target: { value: "0.0000025" },
        });
        fireEvent.click(
          screen.getByRole("button", { name: "Input: possibly per token" }),
        );
        fireEvent.click(
          within(
            await screen.findByRole("dialog", { name: "Possibly per token?" }),
          ).getByRole("button", { name: "Keep as is" }),
        );
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        const popup = await warningPopup();
        expect(
          within(popup).queryByRole("button", { name: "Use built-in" }),
        ).toBeNull();
        expect(
          within(popup).getByRole("button", { name: "Keep as is" }),
        ).toBeVisible();
        fireEvent.click(within(popup).getByRole("button", { name: "Convert" }));

        expect(priceInput("Input")).toHaveValue("2.5");
        await waitFor(() =>
          expect(
            screen.queryByRole("dialog", { name: "Check this price" }),
          ).toBeNull(),
        );
        expect(
          screen.getByRole("button", { name: "Save changes" }),
        ).toBeVisible();
      });

      it("offers Use built-in, not Convert, for a price far above the built-in one", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun, [
            outOfRange(
              "30 per 1M tokens is far from the built-in 2.5: prices are per 1M tokens, not per token",
            ),
          ]),
        );
        renderTab(ADMIN);
        openRow("gpt-4o");
        fireEvent.change(priceInput("Input"), { target: { value: "30" } });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        const popup = await warningPopup();
        expect(
          within(popup).queryByRole("button", { name: "Convert" }),
        ).toBeNull();
        expect(
          within(popup).getByRole("button", { name: "Keep as is" }),
        ).toBeVisible();
        fireEvent.click(
          within(popup).getByRole("button", { name: "Use built-in" }),
        );

        expect(priceInput("Input")).toHaveValue("2.5");
      });

      it("hides the warning with Keep as is, and still needs Save anyway", async () => {
        await saveWithWarnings([outOfRange(FAR_FROM_BUILT_IN)]);

        fireEvent.click(
          within(await warningPopup()).getByRole("button", {
            name: "Keep as is",
          }),
        );

        await waitFor(() =>
          expect(
            screen.queryByRole("dialog", { name: "Check this price" }),
          ).toBeNull(),
        );
        expect(
          screen.queryByRole("button", { name: "Input: check this price" }),
        ).toBeNull();
        expect(priceInput("Input")).toHaveValue("0.5");
        expect(
          screen.getByRole("button", { name: "Save anyway" }),
        ).toBeVisible();
      });

      it("still needs Save anyway before it saves", async () => {
        await saveWithWarnings([outOfRange(FAR_FROM_BUILT_IN)]);

        expect(mutateAsync).toHaveBeenCalledTimes(1);
        expect(mutateAsync.mock.lastCall![0].dryRun).toBe(true);

        fireEvent.click(screen.getByRole("button", { name: "Save anyway" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
      });

      it("keeps a warning with no shown price field in the list to check", async () => {
        await saveWithWarnings([
          outOfRange(FAR_FROM_BUILT_IN),
          {
            row: 0,
            field: null,
            code: "big_change",
            message: "Prices change by more than 50%",
          },
          {
            row: 0,
            field: "cache_write_price",
            code: "price_out_of_range",
            message: "Cache write is far from the built-in price",
          },
        ]);

        const listed = screen.getByTestId("model-price-warnings");
        expect(listed).toHaveTextContent("Check these before saving");
        expect(within(listed).getAllByRole("listitem")).toHaveLength(2);
        expect(listed).toHaveTextContent("Prices change by more than 50%");
        expect(listed).toHaveTextContent(
          "Cache write is far from the built-in price",
        );
        expect(listed).not.toHaveTextContent(FAR_FROM_BUILT_IN);
        expect(await warningPopup()).toHaveTextContent(FAR_FROM_BUILT_IN);
      });

      it("goes once its field is edited", async () => {
        await saveWithWarnings([outOfRange(FAR_FROM_BUILT_IN)]);

        fireEvent.change(priceInput("Input"), { target: { value: "2.4" } });

        expect(screen.queryByText(FAR_FROM_BUILT_IN)).toBeNull();
        expect(
          screen.getByRole("button", { name: "Save changes" }),
        ).toBeVisible();
      });

      it("opens only the first warned price by itself, then the next once that one is kept", async () => {
        const OUTPUT_FAR = "Output is far from the built-in price";
        await saveWithWarnings([
          outOfRange(FAR_FROM_BUILT_IN),
          { ...outOfRange(OUTPUT_FAR), field: "output_price" },
        ]);

        const first = await warningPopup();
        expect(first).toHaveTextContent(FAR_FROM_BUILT_IN);
        expect(
          screen.getAllByRole("dialog", { name: "Check this price" }),
        ).toHaveLength(1);

        fireEvent.click(
          within(first).getByRole("button", { name: "Keep as is" }),
        );

        await waitFor(() =>
          expect(
            screen.getByRole("dialog", { name: "Check this price" }),
          ).toHaveTextContent(OUTPUT_FAR),
        );
      });

      it("doesn't stop a later save on a price already kept", async () => {
        await saveWithWarnings([outOfRange(FAR_FROM_BUILT_IN)]);
        fireEvent.click(
          within(await warningPopup()).getByRole("button", {
            name: "Keep as is",
          }),
        );
        fireEvent.change(screen.getByLabelText("Note"), {
          target: { value: "Agreed with finance" },
        });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(3));
        expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
      });
    });

    it("shows the backend's 422 problems for this model under its field", async () => {
      mutateAsync.mockRejectedValue({
        response: {
          status: 422,
          data: {
            errors: [
              {
                row: 0,
                field: "input_price",
                code: "price_too_high",
                message: "input_price is over 100000 per 1M tokens",
              },
              {
                row: 1,
                field: "output_price",
                code: "price_too_high",
                message: "someone else's row",
              },
            ],
            warnings: [],
          },
        },
      });
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        await screen.findByText("input_price is over 100000 per 1M tokens"),
      ).toBeVisible();
      expect(
        screen.getByText("acme-llama-70b on any provider: someone else's row"),
      ).toBeVisible();
    });

    it("says why deleting a model failed when an alias still prices like it", async () => {
      mutateAsync.mockRejectedValue({
        response: {
          status: 422,
          data: {
            errors: [
              {
                row: 1,
                field: "alias_of",
                code: "alias_target_unpriced",
                message:
                  "Neither the built-in prices nor these rows price 'acme-llama-70b' on any provider",
              },
            ],
            warnings: [],
          },
        },
      });
      catalogState.current = CATALOG_WITH_ALIAS_OF_ACME;
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      fireEvent.click(screen.getByRole("button", { name: /Delete model/ }));
      fireEvent.click(
        within(
          screen.getByRole("dialog", { name: "Delete acme-llama-70b" }),
        ).getByRole("button", { name: "Delete model" }),
      );

      expect(
        await screen.findByText(
          "team-model on gateway is priced like acme-llama-70b. Delete or change that alias first.",
        ),
      ).toBeVisible();
      expect(mutateAsync).toHaveBeenCalledTimes(1);
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(true);
    });

    it("says in the drawer, not in a toast over its buttons, why a save failed", async () => {
      mutateAsync.mockRejectedValue({
        response: {
          status: 503,
          data: { code: 503, message: "Custom model prices are disabled" },
        },
      });
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      const dialog = screen.getByRole("dialog");
      expect(
        await within(dialog).findByText(
          "Custom model prices are turned off on this installation",
        ),
      ).toBeVisible();
      expect(within(dialog).getByText("Prices not saved")).toBeVisible();
      expect(toast).not.toHaveBeenCalled();
    });

    it("reloads the list and keeps the edit when someone else saved first", async () => {
      mutateAsync.mockRejectedValue({ response: { status: 409 } });
      refetch.mockResolvedValue({ isSuccess: true, data: CATALOG });
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(refetch).toHaveBeenCalled());
      expect(priceInput("Input")).toHaveValue("1.9");
      expect(
        screen.getByRole("button", { name: "Save changes" }),
      ).toBeVisible();
    });

    describe("when someone else changes the open model", () => {
      const withAcme = (version: number, changes: object) =>
        catalogOf(version, [
          GPT_4O_ENTRY,
          customEntry({ ...LIST.rows[1], ...changes }),
          TEAM_MODEL_ENTRY,
        ]);
      const sentAcme = () =>
        sentRows().find(
          (row: { model: string }) => row.model === "acme-llama-70b",
        );

      it("shows when their save happened in the header", () => {
        const view = renderTab(ADMIN);

        openRow("acme-llama-70b");
        fireEvent.change(priceInput("Output"), { target: { value: "5" } });
        catalogState.current = withAcme(4, {
          input_price: "2",
          last_updated_at: "2026-11-29T20:08:00Z",
        });
        view.rerender(tabTree(ADMIN));

        expect(
          within(screen.getByRole("dialog")).getByText(
            formatDate("2026-11-29T20:08:00Z"),
          ),
        ).toBeVisible();
      });

      it("loads their change and keeps only my edit on top when the list reloads", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        const view = renderTab(ADMIN);

        openRow("acme-llama-70b");
        fireEvent.change(priceInput("Output"), { target: { value: "5" } });
        catalogState.current = withAcme(4, { input_price: "2" });
        view.rerender(tabTree(ADMIN));

        expect(priceInput("Input")).toHaveValue("2");
        expect(priceInput("Output")).toHaveValue("5");
        expect(
          screen.getByTestId("model-price-changed-elsewhere"),
        ).toHaveTextContent("version 4");

        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
        expect(mutateAsync.mock.lastCall![0].request.expected_version).toBe(4);
        expect(sentAcme()).toEqual({
          model: "acme-llama-70b",
          provider: "",
          kind: "fixed",
          input_price: "2",
          output_price: "5",
        });
      });

      it("after a conflict, shows their prices with only my edit on top and saves that", async () => {
        mutateAsync.mockRejectedValueOnce({ response: { status: 409 } });
        refetch.mockResolvedValue({});
        const view = renderTab(ADMIN);

        openRow("acme-llama-70b");
        fireEvent.change(screen.getByLabelText("Note"), {
          target: { value: "Q4 contract" },
        });
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
        await waitFor(() => expect(refetch).toHaveBeenCalled());
        catalogState.current = withAcme(4, { output_price: "6" });
        view.rerender(tabTree(ADMIN));

        expect(priceInput("Output")).toHaveValue("6");
        expect(screen.getByLabelText("Note")).toHaveValue("Q4 contract");

        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

        await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(3));
        expect(mutateAsync.mock.lastCall![0].request.expected_version).toBe(4);
        expect(sentAcme()).toEqual({
          model: "acme-llama-70b",
          provider: "",
          kind: "fixed",
          input_price: "0.6",
          output_price: "6",
          note: "Q4 contract",
        });
      });

      it("says so when someone removed the open model", () => {
        const view = renderTab(ADMIN);

        openRow("acme-llama-70b");
        catalogState.current = catalogOf(4, [GPT_4O_ENTRY, TEAM_MODEL_ENTRY]);
        view.rerender(tabTree(ADMIN));

        expect(
          screen.getByTestId("model-price-changed-elsewhere"),
        ).toHaveTextContent("removed");
        expect(
          screen.queryByRole("button", { name: /Delete model/ }),
        ).toBeNull();
      });

      it("shows built-in prices and override actions when an alias becomes its own price", () => {
        const [, claudeDefault] = DEFAULTS;
        catalogState.current = catalogOf(
          3,
          [
            ...CATALOG.entries.slice(0, 3),
            aliasEntry(
              {
                id: "row-4",
                model: "gpt-4o-mini",
                provider: "openai",
                kind: "alias",
                alias_of: { model: "gpt-4o", provider: "openai" },
              },
              { ...GPT_4O_BUILT_IN, input_price: "2" },
            ),
          ],
          [claudeDefault],
        );
        const view = renderTab(ADMIN);
        openRow("gpt-4o-mini");
        catalogState.current = catalogOf(
          4,
          [
            ...CATALOG.entries.slice(0, 3),
            overrideEntry(
              {
                id: "row-4",
                model: "gpt-4o-mini",
                provider: "openai",
                kind: "fixed",
                input_price: "0.1",
              },
              GPT_4O_MINI_BUILT_IN,
              { input_price: "0.1", output_price: "0.6" },
            ),
          ],
          [claudeDefault],
        );
        view.rerender(tabTree(ADMIN));

        expect(priceInput("Input")).toHaveValue("0.1");
        expect(priceInput("Output")).toHaveValue("0.6");
        expect(
          screen.getByRole("button", { name: /Restore all defaults/ }),
        ).toBeVisible();
        expect(
          screen.queryByRole("button", { name: /Delete model/ }),
        ).toBeNull();
      });

      it("offers to remove, not restore, when an override becomes an alias", () => {
        const view = renderTab(ADMIN);
        openRow("gpt-4o");
        catalogState.current = catalogOf(4, [
          aliasEntry({
            id: "row-1",
            model: "gpt-4o",
            provider: "openai",
            kind: "alias",
            alias_of: { model: "gpt-4.1", provider: "openai" },
          }),
          ACME_ENTRY,
          TEAM_MODEL_ENTRY,
        ]);
        view.rerender(tabTree(ADMIN));

        expect(screen.getByLabelText("Copy from Model")).toHaveValue("gpt-4.1");
        expect(
          screen.getByRole("button", { name: /Delete model/ }),
        ).toBeVisible();
        expect(
          screen.queryByRole("button", { name: /Restore all defaults/ }),
        ).toBeNull();
      });

      it("leaves the open model alone when another model changes", () => {
        const view = renderTab(ADMIN);

        openRow("acme-llama-70b");
        fireEvent.change(priceInput("Output"), { target: { value: "5" } });
        catalogState.current = catalogOf(4, [
          overrideEntry(
            { ...LIST.rows[0], input_price: "3" },
            GPT_4O_BUILT_IN,
            {
              ...GPT_4O_BUILT_IN,
              input_price: "3",
            },
          ),
          ACME_ENTRY,
          TEAM_MODEL_ENTRY,
        ]);
        view.rerender(tabTree(ADMIN));

        expect(priceInput("Input")).toHaveValue("0.6");
        expect(priceInput("Output")).toHaveValue("5");
        expect(
          screen.queryByTestId("model-price-changed-elsewhere"),
        ).toBeNull();
      });
    });

    it("won't add a second row for a model the organization already prices", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      typeModelName("ACME-llama-70b");
      fireEvent.change(priceInput("Input"), { target: { value: "1" } });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      expect(
        screen.getByText(/This model already has an organization price/),
      ).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("names the saved row when a new model is another spelling of it", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.change(provider, { target: { value: "openai" } });
      fireEvent.blur(provider);
      typeModelName("openai/gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      expect(
        screen.getByText(
          "This model already has an organization price as gpt-4o. Open it from the table to change it.",
        ),
      ).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });
  });

  describe("adding a custom model", () => {
    it("saves a new custom price without asking about its provider", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 3,
            field: "provider",
            code: "provider_unpriced",
            message: "No built-in prices for this provider",
          },
          {
            row: 3,
            field: null,
            code: "no_base",
            message: "No built-in price to compare with",
          },
        ]),
      );
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      typeModelName("acme-finetune-v3");
      fireEvent.change(priceInput("Input"), { target: { value: "2" } });
      fireEvent.change(priceInput("Output"), { target: { value: "8" } });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
      expect(screen.queryByTestId("model-price-warnings")).toBeNull();
    });

    it("saves an alias on a custom provider without asking about it", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 2,
            field: "provider",
            code: "provider_unpriced",
            message: "No built-in price is filed under 'gateway'",
          },
          {
            row: 2,
            field: "model",
            code: "no_base",
            message: "No built-in price for 'team-model' on gateway",
          },
        ]),
      );
      renderTab(ADMIN);

      openRow("team-model");
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Our gateway's name for Sonnet" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
      expect(screen.queryByRole("button", { name: "Save anyway" })).toBeNull();
    });

    it("shows a provider problem under the Provider field, not in a banner", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      typeModelName("acme-finetune-v3");
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.change(provider, { target: { value: "p".repeat(256) } });
      fireEvent.blur(provider);
      fireEvent.change(priceInput("Input"), { target: { value: "2" } });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      const problem = screen.getByText("At most 255 characters");
      expect(problem.parentElement).toContainElement(provider);
      expect(problem.closest("[role=alert]")).toBeNull();
      expect(provider).toHaveClass("border-destructive");
      expect(screen.queryByText("Empty = any provider")).toBeNull();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("treats a typed Any provider as the empty provider", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      typeModelName("acme-finetune-v3");
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.change(provider, { target: { value: "any provider" } });
      fireEvent.blur(provider);
      fireEvent.change(priceInput("Input"), { target: { value: "2" } });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(sentRows()).toContainEqual(
        expect.objectContaining({ model: "acme-finetune-v3", provider: "" }),
      );
    });
  });

  describe("analytics", () => {
    const savedWith = (created: ModelPriceRow[]) =>
      mutateAsync.mockImplementation(async ({ dryRun }) => ({
        ...replaceResult(dryRun),
        created: dryRun ? [] : created,
      }));
    const addedEvents = () =>
      vi
        .mocked(trackEvent)
        .mock.calls.filter(([event]) => event === OpikEvent.MODEL_PRICE_ADDED);

    it("counts one view once the prices and the role have loaded", () => {
      const { rerender } = renderTab({ canEdit: true, isPending: true });
      expect(trackEvent).not.toHaveBeenCalled();

      rerender(tabTree(ADMIN));
      catalogState.current = catalogOfList({ version: 4, rows: LIST.rows });
      rerender(tabTree(ADMIN));

      expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
        OpikEvent.MODEL_PRICES_PAGE_VIEWED,
        { can_edit: true, row_count: 3, custom_rates_enabled: false },
      );
    });

    it("counts a member's view as read-only", () => {
      renderTab({ canEdit: false, isPending: false, organizationName: "Acme" });

      expect(trackEvent).toHaveBeenCalledExactlyOnceWith(
        OpikEvent.MODEL_PRICES_PAGE_VIEWED,
        { can_edit: false, row_count: 3, custom_rates_enabled: false },
      );
    });

    it("counts a new custom model", async () => {
      savedWith([
        {
          model: "acme-finetune-v3",
          provider: "",
          kind: "fixed",
          input_price: "2",
        },
      ]);
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      typeModelName("acme-finetune-v3");
      fireEvent.change(priceInput("Input"), { target: { value: "2" } });
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      await waitFor(() =>
        expect(addedEvents()).toEqual([
          [OpikEvent.MODEL_PRICE_ADDED, { kind: "fixed", type: "custom" }],
        ]),
      );
    });

    it("counts a new price on a built-in model as an override", async () => {
      savedWith([
        {
          model: "gpt-4o-mini",
          provider: "openai",
          kind: "fixed",
          input_price: "0.1",
        },
      ]);
      renderTab(ADMIN);

      openRow("gpt-4o-mini");
      fireEvent.change(priceInput("Input"), { target: { value: "0.1" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() =>
        expect(addedEvents()).toEqual([
          [OpikEvent.MODEL_PRICE_ADDED, { kind: "fixed", type: "override" }],
        ]),
      );
    });

    it("counts a new alias as an alias, as the table shows it", async () => {
      savedWith([
        {
          model: "team-gpt",
          provider: "",
          kind: "alias",
          alias_of: { model: "gpt-4o", provider: "" },
        },
      ]);
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      fireEvent.click(
        screen.getByRole("radio", { name: "Copy from existing model" }),
      );
      fireEvent.change(screen.getByLabelText("Model name"), {
        target: { value: "team-gpt" },
      });
      fireEvent.focus(screen.getByLabelText("Copy from Model"));
      fireEvent.click(await screen.findByRole("option", { name: "gpt-4o" }));
      fireEvent.click(screen.getByRole("button", { name: "Add model" }));

      await waitFor(() =>
        expect(addedEvents()).toEqual([
          [OpikEvent.MODEL_PRICE_ADDED, { kind: "alias", type: "alias" }],
        ]),
      );
    });

    it("doesn't count an edit to a model that already has a price", async () => {
      savedWith([]);
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      fireEvent.change(priceInput("Input"), { target: { value: "0.7" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false);
      expect(addedEvents()).toEqual([]);
    });
  });

  describe("leaving the page with unsaved edits", () => {
    beforeEach(() => {
      blockerCalls.length = 0;
    });

    it("guards the price drawer only once a price is edited, and its Discard closes it", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      expect(lastBlockerTitled("Discard your changes?")?.condition).toBe(false);

      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      const guard = lastBlockerTitled("Discard your changes?")!;
      expect(guard.condition).toBe(true);

      act(() => guard.onLeave!());

      expect(screen.queryByRole("button", { name: "Save changes" })).toBeNull();
    });

    it("stops guarding the price drawer once an edit is undone, and closes it without asking", () => {
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Contract rate, renewed" },
      });
      expect(lastBlockerTitled("Discard your changes?")?.condition).toBe(true);

      fireEvent.change(priceInput("Input"), { target: { value: "2.00" } });
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Contract rate " },
      });
      expect(lastBlockerTitled("Discard your changes?")?.condition).toBe(false);

      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
      expect(screen.queryByText("Discard your changes?")).toBeNull();
      expect(screen.queryByRole("button", { name: "Save changes" })).toBeNull();
    });

    it("never guards a drawer its viewer cannot save", () => {
      renderTab();

      openRow("gpt-4o");

      expect(
        blockerCalls
          .filter((options) => options.title === "Discard your changes?")
          .every((options) => !options.condition),
      ).toBe(true);
    });

    it("guards the batch drawer only while it holds text", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      expect(lastBlockerTitled("Discard this update?")?.condition).toBe(false);

      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: "model,input_price_per_1m\nx,1" },
      });
      const guard = lastBlockerTitled("Discard this update?")!;
      expect(guard.condition).toBe(true);

      act(() => guard.onLeave!());

      expect(
        screen.queryByRole("button", { name: "Preview changes" }),
      ).toBeNull();
    });
  });

  describe("batch update", () => {
    const UPLOAD = JSON.stringify({
      "gpt-4o": { litellm_provider: "openai", input_cost_per_token: 0.0000018 },
      "fresh-model": {
        input_cost_per_token: 0.000001,
        output_cost_per_token: 0.000002,
      },
    });

    const pasteAndPreview = (value: string) => {
      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), { target: { value } });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));
    };

    it("previews the upload merged into the list, then saves it", async () => {
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun),
        created: [request.rows[3]],
        updated: [{ before: LIST.rows[0], after: request.rows[0] }],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "1 added, 1 changed",
      );
      expect(mutateAsync.mock.lastCall![0].dryRun).toBe(true);
      expect(sentRows().map((row: { model: string }) => row.model)).toEqual([
        "gpt-4o",
        "acme-llama-70b",
        "team-model",
        "fresh-model",
      ]);
      expect(sentRows()[0]).toMatchObject({
        input_price: "1.8",
        note: "Contract rate",
      });

      const save = screen.getByRole("button", { name: "Save 2 changes" });
      await waitFor(() => expect(save).toBeEnabled(), { timeout: 2000 });
      fireEvent.click(save);

      await waitFor(() =>
        expect(mutateAsync.mock.lastCall![0].dryRun).toBe(false),
      );
    });

    describe("Preview and Save", () => {
      const previewed = () =>
        mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
          ...replaceResult(dryRun),
          created: [request.rows[3]],
          updated: [{ before: LIST.rows[0], after: request.rows[0] }],
        }));
      const savesSent = () =>
        mutateAsync.mock.calls.filter(([call]) => !call.dryRun).length;

      it("keeps Save a button of its own, off until a preview has changes", async () => {
        previewed();
        renderTab(ADMIN);

        fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
        expect(
          screen.getByRole("button", { name: "Save changes" }),
        ).toBeDisabled();
        fireEvent.change(screen.getByRole("textbox"), {
          target: { value: UPLOAD },
        });
        fireEvent.click(
          screen.getByRole("button", { name: "Preview changes" }),
        );

        await screen.findByTestId("batch-preview");
        expect(
          screen.getByRole("button", { name: "Preview changes" }),
        ).toBeEnabled();
        expect(
          screen.getByRole("button", { name: "Save 2 changes" }),
        ).toBeInTheDocument();
      });

      it("doesn't save on a second click of Preview, nor on Save right after the preview shows", async () => {
        previewed();
        renderTab(ADMIN);

        pasteAndPreview(UPLOAD);
        await screen.findByTestId("batch-preview");
        fireEvent.click(
          screen.getByRole("button", { name: "Preview changes" }),
        );
        await screen.findByTestId("batch-preview");
        const save = screen.getByRole("button", { name: "Save 2 changes" });
        expect(save).toBeDisabled();
        fireEvent.click(save);

        expect(savesSent()).toBe(0);
        await waitFor(() => expect(save).toBeEnabled(), { timeout: 2000 });
        expect(savesSent()).toBe(0);
      });

      it("keeps Save off for the whole delay after a second preview that comes soon after the first", async () => {
        vi.useFakeTimers();
        const settle = () =>
          act(async () => {
            for (let i = 0; i < 10; i += 1) await Promise.resolve();
          });
        const wait = (ms: number) =>
          act(async () => {
            vi.advanceTimersByTime(ms);
          });
        try {
          previewed();
          renderTab(ADMIN);

          pasteAndPreview(UPLOAD);
          await settle();
          expect(screen.getByTestId("batch-preview")).toBeInTheDocument();
          await wait(500);
          fireEvent.click(
            screen.getByRole("button", { name: "Preview changes" }),
          );
          await settle();
          const save = screen.getByRole("button", { name: "Save 2 changes" });

          await wait(500);
          expect(save).toBeDisabled();
          await wait(250);
          expect(save).toBeEnabled();
        } finally {
          vi.useRealTimers();
        }
      });

      it("previews the text as it is when Preview is clicked", async () => {
        previewed();
        renderTab(ADMIN);

        pasteAndPreview(UPLOAD);
        await screen.findByTestId("batch-preview");
        fireEvent.change(screen.getByRole("textbox"), {
          target: { value: "model,provider,input_price_per_1m\nfresh,acme,1" },
        });
        expect(screen.queryByTestId("batch-preview")).toBeNull();
        fireEvent.click(
          screen.getByRole("button", { name: "Preview changes" }),
        );

        await screen.findByTestId("batch-preview");
        expect(sentRows().at(-1)).toMatchObject({
          model: "fresh",
          provider: "acme",
          input_price: "1",
        });
      });

      it("drops a preview of text that changed while it was loading", async () => {
        let answer: (value: unknown) => void = () => {};
        mutateAsync.mockImplementation(
          ({ dryRun }) =>
            new Promise((resolve) => {
              answer = () => resolve(replaceResult(dryRun));
            }),
        );
        renderTab(ADMIN);

        pasteAndPreview(UPLOAD);
        fireEvent.change(screen.getByRole("textbox"), {
          target: { value: `${UPLOAD} ` },
        });
        await act(async () => answer(undefined));

        expect(screen.queryByTestId("batch-preview")).toBeNull();
      });

      it("scrolls the preview and the errors into view", async () => {
        const scrollIntoView = vi.spyOn(Element.prototype, "scrollIntoView");
        previewed();
        renderTab(ADMIN);

        pasteAndPreview("{ not json");
        expect(scrollIntoView).toHaveBeenCalledTimes(1);
        fireEvent.change(screen.getByRole("textbox"), {
          target: { value: UPLOAD },
        });
        fireEvent.click(
          screen.getByRole("button", { name: "Preview changes" }),
        );

        const preview = await screen.findByTestId("batch-preview");
        await waitFor(() =>
          expect(scrollIntoView.mock.contexts.at(-1)).toContain(preview),
        );
        scrollIntoView.mockRestore();
      });

      it("shows the preview above the file format help", async () => {
        previewed();
        renderTab(ADMIN);

        pasteAndPreview(UPLOAD);
        const preview = await screen.findByTestId("batch-preview");
        const help = screen.getByRole("button", { name: "File format" });

        expect(
          preview.compareDocumentPosition(help) &
            Node.DOCUMENT_POSITION_FOLLOWING,
        ).toBeTruthy();
      });

      it("closes without asking when the preview says nothing would change", async () => {
        mutateAsync.mockImplementation(async ({ dryRun }) =>
          replaceResult(dryRun),
        );
        renderTab(ADMIN);

        pasteAndPreview(UPLOAD);
        await screen.findByRole("button", { name: "Nothing to save" });
        fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

        expect(screen.queryByText("Discard this update?")).toBeNull();
        expect(screen.queryByText("Batch update prices")).toBeNull();
      });
    });

    it("lists the keys of each file format and four short tips", () => {
      renderTab(ADMIN);
      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.click(screen.getByRole("button", { name: "File format" }));

      const format = screen.getByTestId("batch-update-format");
      expect(format).toHaveTextContent(
        "JSON: LiteLLM format, keyed by model name, prices per token",
      );
      expect(format).toHaveTextContent(
        "CSV: one row per model, prices per 1M tokens",
      );
      expect(
        Array.from(format.querySelectorAll("p > code")).map(
          (key) => key.textContent,
        ),
      ).toEqual([
        "litellm_provider",
        "input_cost_per_token",
        "output_cost_per_token",
        "cache_read_input_token_cost",
        "cache_creation_input_token_cost",
        "note",
        "model",
        "provider",
        "input_price_per_1m",
        "output_price_per_1m",
        "cache_read_price_per_1m",
        "cache_write_price_per_1m",
        "priced_like",
        "note",
      ]);
      expect(
        within(format)
          .getAllByRole("listitem")
          .map((tip) => tip.textContent),
      ).toEqual([
        "Files from Export (CSV or JSON) work as they are.",
        "Leave the provider out for any provider.",
        "For an alias, set priced_like, e.g. gpt-4o on openai.",
        "In a CSV, an empty cell clears that value and a missing column keeps it. Default rows are skipped.",
      ]);
    });

    it("counts the uploaded models that stay the same", async () => {
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun),
        created: [request.rows[3]],
        updated: [{ before: LIST.rows[0], after: request.rows[0] }],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: {
          value: JSON.stringify({
            ...JSON.parse(UPLOAD),
            "acme-llama-70b": {
              input_cost_per_token: 0.0000006,
              output_cost_per_token: 0.0000006,
            },
          }),
        },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "1 added, 1 changed, 1 unchanged",
      );
    });

    it("says there is nothing to save when every uploaded model stays the same", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "2 unchanged",
      );
      expect(
        screen.getByRole("button", { name: "Nothing to save" }),
      ).toBeDisabled();
    });

    it("names the model and the field when the backend rejects a price", async () => {
      mutateAsync.mockRejectedValue({
        response: {
          status: 422,
          data: {
            errors: [
              {
                row: 0,
                field: "input_price",
                code: "price_too_high",
                message: "input_price is over 100000 per 1M tokens",
              },
            ],
            warnings: [],
          },
        },
      });
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(
        await screen.findByText(
          "gpt-4o on openai: Input price is over $100,000 per 1M tokens. Prices in the file are per token.",
        ),
      ).toBeVisible();
    });

    it("closes on a click outside, asking first when something is pasted", async () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      await clickOutside();
      fireEvent.click(
        await screen.findByRole("button", { name: "Keep editing" }),
      );
      fireEvent.change(screen.getByRole("textbox"), { target: { value: "" } });
      await clickOutside();

      await waitFor(() =>
        expect(screen.queryByText("Batch update prices")).toBeNull(),
      );
    });

    it("asks before throwing away a pasted update", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      fireEvent.click(screen.getByRole("button", { name: "Close" }));
      fireEvent.click(screen.getByRole("button", { name: "Keep editing" }));

      expect(screen.getByRole("textbox")).toHaveValue(UPLOAD);

      fireEvent.click(screen.getByRole("button", { name: "Close" }));
      fireEvent.click(screen.getByRole("button", { name: "Discard" }));

      expect(screen.queryByText("Batch update prices")).toBeNull();
    });

    it("shows only the warnings about the uploaded models", async () => {
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun, [
          { row: 0, field: "input_price", message: "gpt-4o got cheaper" },
          { row: 1, field: "model", message: "someone else's row" },
          { row: 3, field: "output_price", message: "fresh-model is pricey" },
        ]),
        created: [request.rows[3]],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      const warnings = await screen.findByTestId("batch-preview-warnings");
      expect(warnings).toHaveTextContent("Check these before saving");
      expect(within(warnings).getAllByRole("listitem")).toHaveLength(2);
      expect(warnings).not.toHaveTextContent("someone else's row");
    });

    it("names the row and its old and new price in a far-from-saved warning", async () => {
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun, [
          {
            row: 0,
            field: "input_price",
            code: "far_from_saved",
            message:
              "Input price changed from 2 to 18 per 1M tokens, over 3 times the saved price",
          },
        ]),
        updated: [{ before: LIST.rows[0], after: request.rows[0] }],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: UPLOAD },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(
        await screen.findByTestId("batch-preview-warnings"),
      ).toHaveTextContent(
        "gpt-4o on openai: Input price changed from 2 to 18 per 1M tokens, over 3 times the saved price",
      );
    });

    it("installs only the opik-price skill and says it needs an admin's API key", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.mouseDown(
        screen.getByRole("tab", { name: "Use the Opik skill" }),
      );

      expect(
        screen.getByText(
          "npx skills add comet-ml/opik-skills --skill opik-price",
        ),
      ).toBeTruthy();
      expect(
        screen.getByText(
          "The skill needs an Opik API key of an organization admin.",
        ),
      ).toBeTruthy();
      expect(screen.queryByText(/-g --all/)).toBeNull();
      expect(screen.queryByText(/custom price fields/)).toBeNull();
    });

    it("leaves out the warnings of uploaded rows that stay as saved", async () => {
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun, [
          { row: 1, field: "model", message: "acme has no built-in price" },
          { row: 3, field: "output_price", message: "fresh is pricey" },
        ]),
        created: [request.rows[3]],
      }));
      renderTab(ADMIN);

      pasteAndPreview(
        [
          "model,provider,input_price_per_1m,output_price_per_1m",
          "acme-llama-70b,Any provider,0.6,0.6",
          "fresh,x,1,2",
        ].join("\n"),
      );

      const warnings = await screen.findByTestId("batch-preview-warnings");
      expect(warnings).toHaveTextContent("fresh is pricey");
      expect(warnings).not.toHaveTextContent("acme has no built-in price");
    });

    it("shows a warning that an uploaded row raises on a row it leaves as saved", async () => {
      const needsProvider = {
        row: 2,
        field: "alias_of.provider",
        code: "alias_target_needs_provider",
        message: "no single provider prices it under that name",
      };
      mutateAsync.mockImplementation(async ({ dryRun, request }) => {
        const isUpload = request.rows.some(
          (row: { model: string }) => row.model === "fresh",
        );
        return {
          ...replaceResult(dryRun, isUpload ? [needsProvider] : []),
          created: isUpload ? [request.rows[3]] : [],
        };
      });
      renderTab(ADMIN);

      pasteAndPreview(
        "model,provider,input_price_per_1m,output_price_per_1m\nfresh,ollama,1,2",
      );

      const warnings = await screen.findByTestId("batch-preview-warnings");
      expect(warnings).toHaveTextContent(
        "no single provider prices it under that name",
      );
    });

    it("lists every problem of a file at once, not one kind per try", () => {
      renderTab(ADMIN);

      pasteAndPreview(
        [
          "model,provider,input_price_per_1m,ouput_price_per_1m",
          "bad,acme,abc,1",
          "dup,acme,1,2",
          "dup,acme,3,4",
        ].join("\n"),
      );

      [
        'Unknown column "ouput_price_per_1m". Did you mean "output_price_per_1m"?',
        "Line 2 (bad): input_price_per_1m must be a number of dollars per 1M tokens, 0 or more.",
        "dup on acme appears more than once. Keep one row per model and provider.",
      ].forEach((problem) => expect(screen.getByText(problem)).toBeVisible());
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("refuses a CSV that lists one model twice instead of keeping the last row", () => {
      renderTab(ADMIN);

      pasteAndPreview(
        [
          "model,provider,input_price_per_1m,output_price_per_1m",
          "csv-dup,acme,1,2",
          "CSV-dup ,acme,3,4",
        ].join("\n"),
      );

      expect(
        screen.getByText(
          "CSV-dup on acme appears more than once. Keep one row per model and provider.",
        ),
      ).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("says in the drawer, not in a toast over its buttons, why a preview failed", async () => {
      mutateAsync.mockRejectedValue({ response: { status: 409 } });
      refetch.mockResolvedValue({ isSuccess: true, data: CATALOG });
      renderTab(ADMIN);

      pasteAndPreview("model,provider,input_price_per_1m\nfresh,acme,1");

      const dialog = screen.getByRole("dialog");
      expect(
        await within(dialog).findByText(
          /Someone else saved the prices while you were editing/,
        ),
      ).toBeVisible();
      expect(within(dialog).getByText("Prices not saved")).toBeVisible();
      expect(toast).not.toHaveBeenCalled();
    });

    it("refuses a JSON file that lists one model twice instead of keeping the last one", () => {
      renderTab(ADMIN);

      pasteAndPreview(
        `{
          "json-dup": { "litellm_provider": "acme", "input_cost_per_token": 0.000001 },
          "json-dup": { "litellm_provider": "acme", "input_cost_per_token": 0.000003 }
        }`,
      );

      expect(
        screen.getByText(
          "json-dup on acme appears more than once. Keep one row per model and provider.",
        ),
      ).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("counts the saved and the new rows when the list would grow past its limit", () => {
      renderTab(ADMIN);

      pasteAndPreview(
        [
          "model,provider,input_price_per_1m",
          ...Array.from({ length: 998 }, (_, i) => `bulk-${i},acme,1`),
        ].join("\n"),
      );

      expect(
        screen.getByText(
          "The price list can hold at most 1,000 models. With this update it would have 1,001: 3 saved now and 998 new.",
        ),
      ).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("skips the Default rows of an exported file and says so in the preview", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      pasteAndPreview(
        [
          "model,provider,type,priced_like,input_price_per_1m,output_price_per_1m,note",
          "gpt-4o,openai,Override,,2,,Contract rate",
          "gpt-4o-mini,openai,Default,,0.15,0.6,",
          "claude-sonnet-4-5,anthropic,Default,,3,15,",
        ].join("\n"),
      );

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "Skipped 2 rows of type Default: they use the built-in price. To set your own price, change the type to Override.",
      );
      expect(sentRows().map((row: { model: string }) => row.model)).toEqual([
        "gpt-4o",
        "acme-llama-70b",
        "team-model",
      ]);
    });

    it("lists a name_normalized warning as a note, not as something to check", async () => {
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun, [
          {
            row: 3,
            field: "model",
            code: "name_normalized",
            message:
              "Matches spans whose model, without the part before its first '/', is 'llama3.2'",
          },
        ]),
        created: [request.rows[3]],
      }));
      renderTab(ADMIN);

      pasteAndPreview(
        "model,provider,input_price_per_1m\nlocal/llama3.2,ollama,0.1",
      );

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "local/llama3.2 on ollama: Matches spans whose model, without the part before its first '/', is 'llama3.2'",
      );
      expect(screen.queryByTestId("batch-preview-warnings")).toBeNull();
    });

    it("leaves out the name notes when the upload changes nothing", async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 3,
            field: "model",
            code: "name_normalized",
            message:
              "Matches spans whose model, without the part before its first '/', is 'llama3.2'",
          },
        ]),
      );
      renderTab(ADMIN);

      pasteAndPreview(
        [
          "model,provider,type,input_price_per_1m",
          "local/llama3.2,ollama,Custom,0.1",
          "gpt-4o,openai,Default,2.5",
        ].join("\n"),
      );

      const preview = await screen.findByTestId("batch-preview");
      expect(preview).toHaveTextContent("1 unchanged");
      expect(preview).toHaveTextContent("Skipped 1 row of type Default");
      expect(preview).not.toHaveTextContent("Matches spans whose model");
      expect(
        screen.getByRole("button", { name: "Nothing to save" }),
      ).toBeDisabled();
    });

    it("explains what is wrong with the file instead of sending it", () => {
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: "{ not json" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(screen.getByText(/This isn't valid JSON/)).toBeVisible();
      expect(mutateAsync).not.toHaveBeenCalled();
    });
  });

  describe("custom rates", () => {
    const WEB_SEARCH = {
      id: "field-1",
      field_key: "web_search_requests",
      label: "Web searches",
      category: "request" as const,
      unit: "request" as const,
      rate_per: 1000,
    };
    const AUDIO = {
      field_key: "audio_input_tokens",
      label: "Audio input tokens",
      category: "audio" as const,
      unit: "token" as const,
      rate_per: 1_000_000,
      built_in: true,
    };
    const withRates = (enabled = true) => {
      catalogState.current = catalogOfList({
        ...LIST,
        rows: [
          {
            ...LIST.rows[0],
            custom_rates: enabled
              ? [{ field_key: "web_search_requests", rate: "10" }]
              : undefined,
          },
          ...LIST.rows.slice(1),
        ],
        fields: enabled ? [WEB_SEARCH] : undefined,
        built_in_fields: enabled ? [AUDIO] : undefined,
        custom_rates_enabled: enabled,
      });
    };
    const addPrice = (typed?: string) => {
      fireEvent.click(screen.getByRole("button", { name: "Add price" }));
      const names = screen.getAllByRole("combobox", {
        name: "Field or usage key",
      });
      const name = names[names.length - 1];
      fireEvent.focus(name);
      if (typed) fireEvent.change(name, { target: { value: typed } });
      return name;
    };
    const rateInput = (label: string) =>
      screen.getByRole("textbox", { name: `Rate for ${label}` });
    const rateLine = (label: string) =>
      rateInput(label).closest<HTMLElement>(
        '[data-testid="custom-rate-line"]',
      )!;
    const saveDrawer = async () => {
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
      await waitFor(() => expect(mutateAsync).toHaveBeenCalledTimes(2));
    };

    it("shows no fields switch or rates while custom rates are off", () => {
      withRates(false);
      renderTab(ADMIN);

      expect(
        screen.queryByRole("button", { name: "Manage fields" }),
      ).toBeNull();
      expect(screen.queryByRole("columnheader", { name: /More/ })).toBeNull();
      openRow("gpt-4o");
      expect(screen.queryAllByTestId("custom-rate-line")).toHaveLength(0);
    });

    it("sends no rates while custom rates are off, so the saved ones are kept", async () => {
      withRates(false);
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(priceInput("Input"), { target: { value: "1.9" } });
      await saveDrawer();

      expect(sentRows()[0]).not.toHaveProperty("custom_rates");
    });

    it("leaves custom rates out of the batch paste example while they are off", () => {
      withRates(false);
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));

      expect(
        screen.getByRole("textbox").getAttribute("placeholder"),
      ).not.toContain("custom_rates");
    });

    it("shows custom rates in the batch paste example, and the example previews as it is", async () => {
      withRates();
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      const example =
        screen.getByRole("textbox").getAttribute("placeholder") ?? "";
      expect(example).toContain('"custom_rates"');
      fireEvent.change(screen.getByRole("textbox"), {
        target: { value: example },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      await waitFor(() => expect(mutateAsync).toHaveBeenCalled());
      const { request } = mutateAsync.mock.lastCall![0];
      expect(
        request.rows.find(
          (row: { model: string }) => row.model === "acme-finetune-v3",
        ).custom_rates,
      ).toEqual([{ field_key: "clip_seconds", rate: "0.002" }]);
      expect(request.fields).toContainEqual(
        expect.objectContaining({ field_key: "clip_seconds", unit: "second" }),
      );
    });

    it("shows no More column or Manage fields while custom rates are on", () => {
      withRates();
      renderTab(ADMIN);

      expect(
        screen.queryByRole("button", { name: "Manage fields" }),
      ).toBeNull();
      expect(screen.queryByRole("columnheader", { name: /More/ })).toBeNull();
      expect(
        within(rowOf("gpt-4o")).queryByRole("button", { name: /more price/ }),
      ).toBeNull();
    });

    describe("field columns", () => {
      const openColumnsMenu = () =>
        fireEvent.pointerDown(
          screen.getByTestId("columns-button"),
          new PointerEvent("pointerdown", { bubbles: true, button: 0 }),
        );
      const menuItem = (name: RegExp) => screen.findByRole("button", { name });
      const precedes = (first: HTMLElement, second: HTMLElement) =>
        Boolean(
          first.compareDocumentPosition(second) &
          Node.DOCUMENT_POSITION_FOLLOWING,
        );
      const fieldCellOf = (model: string) => {
        const index = screen
          .getAllByRole("columnheader")
          .findIndex(
            (header) => header.textContent === "Web searches /1K requests",
          );
        return rowOf(model).querySelectorAll("td")[index];
      };

      it("lists each field after Cache write in the Columns menu, hidden by default", async () => {
        withRates();
        renderTab(ADMIN);

        openColumnsMenu();
        const cacheWrite = await menuItem(/^Cache write/);
        const audio = await menuItem(/^Audio input tokens \/1M tok/);
        const webSearches = await menuItem(/^Web searches \/1K requests/);
        const lastUpdated = await menuItem(/^Last updated/);

        expect(precedes(cacheWrite, audio)).toBe(true);
        expect(precedes(audio, webSearches)).toBe(true);
        expect(precedes(webSearches, lastUpdated)).toBe(true);
        expect(within(webSearches).getByRole("checkbox")).not.toBeChecked();
        expect(
          screen.queryByRole("columnheader", { name: /Web searches/ }),
        ).toBeNull();
      });

      it("counts every hidden field column with the hidden prices, built-in ones too", async () => {
        withRates();
        renderTab(ADMIN);

        expect(screen.getByTestId("hidden-price-columns")).toHaveTextContent(
          /^\+4$/,
        );
        fireEvent.pointerMove(screen.getByTestId("columns-button"), {
          pointerType: "mouse",
        });
        expect(
          await screen.findByRole("tooltip", {}, { timeout: 2000 }),
        ).toHaveTextContent(
          /^Columns · 4 price fields hidden: Cache read, Cache write, Audio input tokens, Web searches$/,
        );
      });

      it("lists the organization's custom fields from the toolbar, with the limit", () => {
        withRates();
        renderTab(ADMIN);

        fireEvent.click(screen.getByRole("button", { name: "Custom fields" }));

        const list = screen.getByRole("list", { name: "Custom fields" });
        expect(list).toHaveTextContent(
          "Web searchesweb_search_requests · per 1K requests · 1 model",
        );
        expect(list).not.toHaveTextContent("Audio input tokens");
        expect(screen.getByText("1 of 50")).toBeInTheDocument();
      });

      it("offers no custom fields list while custom rates are off", () => {
        withRates(false);
        renderTab(ADMIN);

        expect(
          screen.queryByRole("button", { name: "Custom fields" }),
        ).toBeNull();
      });

      it("offers no field columns while custom rates are off", async () => {
        withRates(false);
        renderTab(ADMIN);

        openColumnsMenu();
        await menuItem(/^Cache write/);

        expect(
          screen.queryByRole("button", { name: /^Web searches/ }),
        ).toBeNull();
      });

      it("shows the rate each model bills, from the row that prices a dated name and an alias's target", () => {
        withRates();
        const loaded = catalogState.current as ModelPriceCatalog;
        const ourGpt = {
          id: "row-4",
          model: "our-gpt",
          provider: "openai",
          kind: "alias" as const,
          alias_of: { model: "gpt-4o", provider: "" },
        };
        catalogState.current = {
          ...loaded,
          entries: [
            ...loaded.entries,
            aliasEntry(ourGpt, { input_price: "2" }),
            {
              ...defaultEntry("gpt-4o-2024-08-06", "openai", GPT_4O_BUILT_IN),
              priced_by: { model: "gpt-4o", provider: "openai" },
            },
          ],
        };
        window.localStorage.setItem(
          "cost-center:selected-columns",
          JSON.stringify(["provider", "field:web_search_requests"]),
        );
        renderTab(ADMIN);

        expect(fieldCellOf("gpt-4o")).toHaveTextContent(/^\$10$/);
        expect(fieldCellOf("gpt-4o").querySelector("svg")).toBeNull();
        expect(fieldCellOf("gpt-4o-2024-08-06")).toHaveTextContent(/^\$10$/);
        expect(fieldCellOf("our-gpt")).toHaveTextContent(/^\$10$/);
        expect(fieldCellOf("our-gpt").querySelector("svg")).not.toBeNull();
        expect(fieldCellOf("acme-llama-70b")).toHaveTextContent("-");
        expect(fieldCellOf("claude-sonnet-4-5")).toHaveTextContent("-");
      });

      it("shows a model billed per second with no token price, and its field rate in full", () => {
        const video = {
          field_key: "video_duration_seconds",
          label: "Video seconds",
          category: "video" as const,
          unit: "second" as const,
          rate_per: 1,
          built_in: true,
        };
        const sora = {
          id: "row-9",
          model: "sora-2",
          provider: "openai",
          kind: "fixed" as const,
          custom_rates: [
            { field_key: "video_duration_seconds", rate: "0.0083333333" },
          ],
        };
        const soraBuiltIn = { input_price: "0", output_price: "0" };
        catalogState.current = {
          ...catalogOf(3, [
            ...CATALOG.entries.slice(0, 3),
            {
              ...overrideEntry(sora, soraBuiltIn, soraBuiltIn),
              mode: "video_generation",
            },
          ]),
          fields: [WEB_SEARCH],
          built_in_fields: [video],
          custom_rates_enabled: true,
        };
        window.localStorage.setItem(
          "cost-center:selected-columns",
          JSON.stringify([
            "input_price",
            "output_price",
            "field:video_duration_seconds",
          ]),
        );
        renderTab(ADMIN);

        const cells = Array.from(rowOf("sora-2").querySelectorAll("td")).map(
          (cell) => cell.textContent,
        );
        expect(cells).toContain("$0.0083333333");
        expect(cells).not.toContain("$0.000");
        expect(cells.filter((cell) => cell === "-")).toHaveLength(2);
        expect(rowOf("gpt-4o")).toHaveTextContent("$2.00");
      });

      it("places a field column after Cache write in a column order saved before it", () => {
        withRates();
        window.localStorage.setItem(
          "cost-center:selected-columns",
          JSON.stringify([
            "provider",
            "cache_write_price",
            "field:web_search_requests",
            "last_updated_at",
          ]),
        );
        window.localStorage.setItem(
          "cost-center:columns-order",
          JSON.stringify([
            "provider",
            "type",
            "input_price",
            "output_price",
            "cache_read_price",
            "cache_write_price",
            "last_updated_at",
            "note",
          ]),
        );
        renderTab(ADMIN);

        expect(
          screen
            .getAllByRole("columnheader")
            .map((header) => header.textContent)
            .filter(Boolean),
        ).toEqual([
          "Model",
          "Provider",
          "Cache write /1M tok",
          "Web searches /1K requests",
          "Last updated",
        ]);
      });
    });

    it("shows what a span of the model should send, for its fields that aren't tokens", () => {
      withRates();
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        rows: [
          {
            ...loaded.rows[0],
            custom_rates: [
              { field_key: "web_search_requests", rate: "10" },
              { field_key: "audio_input_tokens", rate: "40" },
            ],
          },
          ...loaded.rows.slice(1),
        ],
      });
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(
        screen.getByRole("button", { name: "What your spans should send" }),
      );

      const hint = screen.getByTestId("usage-hint");
      expect(hint).toHaveTextContent('"prompt_tokens": 1200');
      expect(hint).toHaveTextContent('"web_search_requests": 3');
      expect(hint).toHaveTextContent("The numbers are only examples.");
      expect(hint).toHaveTextContent('"cache_read_input_tokens": 300');
      expect(hint).not.toHaveTextContent("cache_creation_input_tokens");
      expect(hint).toHaveTextContent(
        "Cached tokens are counted inside prompt_tokens.",
      );
      expect(hint).not.toHaveTextContent("audio_input_tokens");
    });

    it("puts the organization's own token fields in the usage example, but not built-in ones", () => {
      withRates();
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        fields: [
          ...(loaded.fields ?? []),
          {
            field_key: "translation_tokens",
            label: "Translation tokens",
            category: "other",
            unit: "token",
            rate_per: 1_000_000,
          },
        ],
        rows: [
          {
            ...loaded.rows[0],
            custom_rates: [
              { field_key: "audio_input_tokens", rate: "40" },
              { field_key: "translation_tokens", rate: "2" },
            ],
          },
          ...loaded.rows.slice(1),
        ],
      });
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(
        screen.getByRole("button", { name: "What your spans should send" }),
      );

      const hint = screen.getByTestId("usage-hint");
      expect(hint).toHaveTextContent('"translation_tokens": 3');
      expect(hint).not.toHaveTextContent("audio_input_tokens");
    });

    it("writes the usage example in Anthropic's keys for an Anthropic model, its cache apart from input", () => {
      withRates();
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        rows: [
          ...loaded.rows,
          {
            id: "row-9",
            model: "claude-team",
            provider: "anthropic",
            kind: "fixed",
            input_price: "3",
            output_price: "15",
            cache_read_price: "0.3",
            cache_write_price: "3.75",
            custom_rates: [{ field_key: "web_search_requests", rate: "10" }],
          },
        ],
      });
      renderTab(ADMIN);

      openRow("claude-team");
      fireEvent.click(
        screen.getByRole("button", { name: "What your spans should send" }),
      );

      const hint = screen.getByTestId("usage-hint");
      expect(hint).toHaveTextContent(
        '"input_tokens": 1200, "output_tokens": 400, "cache_read_input_tokens": 300, "cache_creation_input_tokens": 100, "web_search_requests": 3',
      );
      expect(hint).not.toHaveTextContent("prompt_tokens");
      expect(hint).toHaveTextContent(
        "Cached tokens are counted apart from input_tokens.",
      );
    });

    it("reads an any-provider model named anthropic/… as Anthropic in the usage example, as the backend does", () => {
      withRates();
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        rows: [
          ...loaded.rows,
          {
            id: "row-10",
            model: "anthropic/claude-gateway",
            provider: "",
            kind: "fixed",
            input_price: "3",
            output_price: "15",
            custom_rates: [{ field_key: "web_search_requests", rate: "10" }],
          },
        ],
      });
      renderTab(ADMIN);

      openRow("anthropic/claude-gateway");
      fireEvent.click(
        screen.getByRole("button", { name: "What your spans should send" }),
      );

      const hint = screen.getByTestId("usage-hint");
      expect(hint).toHaveTextContent('"input_tokens": 1200');
      expect(hint).not.toHaveTextContent("prompt_tokens");
    });

    it("asks for token counts in the usage example of a new model that pays built-in token prices", () => {
      withRates();
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Add model/ }));
      const provider = screen.getByLabelText("Provider");
      fireEvent.focus(provider);
      fireEvent.change(provider, { target: { value: "openai" } });
      fireEvent.blur(provider);
      typeModelName("gpt-4o-mini");
      addPrice("web_search_requests");
      fireEvent.change(rateInput("Web searches"), { target: { value: "10" } });
      fireEvent.click(
        screen.getByRole("button", { name: "What your spans should send" }),
      );

      const hint = screen.getByTestId("usage-hint");
      expect(hint).toHaveTextContent('"prompt_tokens": 1200');
      expect(hint).toHaveTextContent('"web_search_requests": 3');
    });

    it("offers no usage example for a model without custom rates", () => {
      withRates();
      renderTab(ADMIN);

      openRow("acme-llama-70b");

      expect(
        screen.queryByRole("button", { name: "What your spans should send" }),
      ).toBeNull();
    });

    it("shows a rate with its unit in the box and what one unit costs under it", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      const line = rateLine("Web searches");
      expect(line).toHaveTextContent("/1K requests");
      expect(line).toHaveTextContent("web_search_requests");
      expect(line).toHaveTextContent("= $0.01 / request");
      fireEvent.change(rateInput("Web searches"), {
        target: { value: "12.50" },
      });
      expect(line).toHaveTextContent("= $0.0125 / request");
      await saveDrawer();

      expect(sentRows()[0].custom_rates).toEqual([
        { field_key: "web_search_requests", rate: "12.5" },
      ]);
      expect(mutateAsync.mock.lastCall![0].request).not.toHaveProperty(
        "fields",
      );
    });

    it("adds a built-in field from the price list and says what it's quoted per", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      const name = addPrice("audio");
      expect(
        screen.getByRole("option", { name: /Audio input tokens/ }),
      ).toHaveTextContent("audio_input_tokens · per 1M tok");
      expect(screen.queryByRole("option", { name: /Web searches/ })).toBeNull();
      fireEvent.click(
        screen.getByRole("option", { name: /Audio input tokens/ }),
      );
      expect(name).not.toBeInTheDocument();
      const line = rateLine("Audio input tokens");
      expect(line).toHaveTextContent("/1M tok");
      expect(line).toHaveTextContent("= built-in price");
      expect(rateInput("Audio input tokens")).toHaveFocus();
      fireEvent.change(rateInput("Audio input tokens"), {
        target: { value: "40" },
      });
      await saveDrawer();

      expect(sentRows()[0].custom_rates).toEqual([
        { field_key: "audio_input_tokens", rate: "40" },
        { field_key: "web_search_requests", rate: "10" },
      ]);
    });

    it("lists token prices, built-in fields, provider keys and the organization's fields, and hides those the model has", () => {
      withRates();
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      addPrice();

      const list = screen.getByRole("listbox", { name: "Fields to price" });
      expect(
        within(list)
          .getAllByRole("option")
          .map((option) => option.firstChild?.textContent),
      ).toEqual([
        "Cache read",
        "Cache write",
        "Audio input tokens",
        "Web searches · Anthropic",
        "Web searches",
      ]);
      expect(list).toHaveTextContent(
        "You can type any usage key your spans report.",
      );
    });

    it("saves a typed usage key as a new field in the same save as its rate", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      const name = addPrice("server_tool_use.web_fetch_requests");
      expect(
        screen.getByRole("option", {
          name: /Add “server_tool_use.web_fetch_requests” as a new field/,
        }),
      ).toHaveTextContent("Web fetch requests · per request");
      expect(screen.getByRole("listbox")).toHaveTextContent(
        "No matches. You can type any usage key your spans report.",
      );
      fireEvent.blur(name);
      fireEvent.change(rateInput("Web fetch requests"), {
        target: { value: "0.01" },
      });
      const line = rateLine("Web fetch requests");
      expect(line).toHaveTextContent("/request");
      expect(line).toHaveTextContent("New field: Web fetch requests");
      await saveDrawer();

      const { request } = mutateAsync.mock.lastCall![0];
      expect(request.fields).toEqual([
        {
          field_key: "web_search_requests",
          label: "Web searches",
          category: "request",
          unit: "request",
          rate_per: 1000,
        },
        {
          field_key: "server_tool_use.web_fetch_requests",
          label: "Web fetch requests",
          category: "request",
          unit: "request",
          rate_per: 1,
        },
      ]);
      expect(request.rows[0].custom_rates).toEqual([
        { field_key: "server_tool_use.web_fetch_requests", rate: "0.01" },
        { field_key: "web_search_requests", rate: "10" },
      ]);
    });

    describe("Enter in the field picker", () => {
      const withTwoWebFields = () => {
        withRates();
        const loaded = shownList();
        catalogState.current = catalogOfList({
          ...loaded,
          fields: [
            ...(loaded.fields ?? []),
            {
              field_key: "server_tool_use.web_search_requests",
              label: "Web searches (Anthropic)",
              category: "request",
              unit: "request",
              rate_per: 1000,
            },
          ],
        });
      };

      it("picks nothing while the text could mean more than one field", () => {
        withTwoWebFields();
        renderTab(ADMIN);

        openRow("acme-llama-70b");
        const name = addPrice("web");
        fireEvent.keyDown(name, { key: "Enter" });

        expect(name).toHaveValue("web");
        expect(
          screen.queryByRole("textbox", { name: /^Rate for Web searches/ }),
        ).toBeNull();
      });

      it("picks the field whose key is typed in full, wherever it is listed", () => {
        withTwoWebFields();
        renderTab(ADMIN);

        openRow("acme-llama-70b");
        fireEvent.keyDown(addPrice("server_tool_use.web_search_requests"), {
          key: "Enter",
        });

        expect(rateInput("Web searches (Anthropic)")).toBeInTheDocument();
      });

      it("picks the one field the text matches, past the offer to add it as a new field", () => {
        withRates();
        renderTab(ADMIN);

        openRow("acme-llama-70b");
        const name = addPrice("audio");
        expect(
          screen.getByRole("option", { name: /Add “audio” as a new field/ }),
        ).toBeInTheDocument();
        fireEvent.keyDown(name, { key: "Enter" });

        expect(rateLine("Audio input tokens")).toHaveTextContent(
          "audio_input_tokens",
        );
      });

      it("picks nothing on a name two fields share, but still the key typed in full", () => {
        withRates();
        const loaded = shownList();
        catalogState.current = catalogOfList({
          ...loaded,
          fields: [
            ...(loaded.fields ?? []),
            {
              field_key: "team_web_searches",
              label: "Web searches",
              category: "request",
              unit: "request",
              rate_per: 1000,
            },
          ],
        });
        renderTab(ADMIN);

        openRow("acme-llama-70b");
        const name = addPrice("web searches");
        fireEvent.keyDown(name, { key: "Enter" });
        fireEvent.blur(name);
        expect(name).toHaveValue("web searches");
        expect(
          screen.queryByRole("dialog", { name: /^(New|Edit) field$/ }),
        ).toBeNull();

        fireEvent.focus(name);
        fireEvent.change(name, {
          target: { value: "team_web_searches" },
        });
        fireEvent.keyDown(name, { key: "Enter" });

        expect(rateLine("Web searches")).toHaveTextContent("team_web_searches");
      });

      it("picks the option moved to with the arrow keys", () => {
        withTwoWebFields();
        renderTab(ADMIN);

        openRow("acme-llama-70b");
        const name = addPrice("web");
        fireEvent.keyDown(name, { key: "ArrowDown" });
        fireEvent.keyDown(name, { key: "Enter" });

        expect(
          screen.getByRole("textbox", { name: /^Rate for Web searches/ }),
        ).toBeInTheDocument();
      });
    });

    describe("provider keys in the field picker", () => {
      const providerKey = () =>
        screen.getByRole("option", { name: /^Web searches · Anthropic/ });

      it("adds Anthropic's web search key as a field quoted per 1K requests", async () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        addPrice("anthropic");
        expect(providerKey()).toHaveTextContent(
          "server_tool_use.web_search_requests · per 1K requests",
        );
        fireEvent.click(providerKey());
        fireEvent.change(rateInput("Web searches · Anthropic"), {
          target: { value: "10" },
        });
        await saveDrawer();

        const { request } = mutateAsync.mock.lastCall![0];
        expect(request.fields).toContainEqual({
          field_key: "server_tool_use.web_search_requests",
          label: "Web searches · Anthropic",
          category: "request",
          unit: "request",
          rate_per: 1000,
        });
        expect(request.rows[0].custom_rates).toContainEqual({
          field_key: "server_tool_use.web_search_requests",
          rate: "10",
        });
      });

      it("offers the key as itself, not as a new field, when it is typed in full", () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        const name = addPrice("server_tool_use.web_search_requests");

        expect(providerKey()).toBeInTheDocument();
        expect(
          screen.queryByRole("option", { name: /as a new field/ }),
        ).toBeNull();
        fireEvent.keyDown(name, { key: "Enter" });
        expect(rateLine("Web searches · Anthropic")).toHaveTextContent(
          "/1K requests",
        );
      });

      it("reuses the organization's field for the key in another letter case, listed once", async () => {
        withRates();
        const loaded = shownList();
        catalogState.current = catalogOfList({
          ...loaded,
          fields: [
            ...(loaded.fields ?? []),
            {
              field_key: "Server_Tool_Use.Web_Search_Requests",
              label: "Searches",
              category: "request",
              unit: "request",
              rate_per: 1,
            },
          ],
        });
        renderTab(ADMIN);

        openRow("gpt-4o");
        addPrice("searches");
        expect(screen.queryByRole("option", { name: /^Searches/ })).toBeNull();
        expect(providerKey()).toHaveTextContent(
          "Server_Tool_Use.Web_Search_Requests · per request",
        );
        fireEvent.click(providerKey());
        fireEvent.change(rateInput("Searches"), { target: { value: "0.01" } });
        await saveDrawer();

        const { request } = mutateAsync.mock.lastCall![0];
        expect(request.fields).toBeUndefined();
        expect(request.rows[0].custom_rates).toContainEqual({
          field_key: "Server_Tool_Use.Web_Search_Requests",
          rate: "0.01",
        });
      });
    });

    it("takes a typed key or name as the field it names", () => {
      withRates();
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      fireEvent.blur(addPrice("WEB_SEARCH_REQUESTS"));
      expect(rateLine("Web searches")).toHaveTextContent("web_search_requests");

      fireEvent.blur(addPrice("cache read"));
      expect(priceInput("Cache read")).toBeInTheDocument();
      expect(
        screen.queryByRole("combobox", { name: "Field or usage key" }),
      ).toBeNull();
    });

    it("makes no new field of text a saved field still matches when leaving the box", () => {
      withRates();
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      const name = addPrice("web");
      fireEvent.blur(name);

      expect(
        screen.queryByRole("dialog", { name: /^(New|Edit) field$/ }),
      ).toBeNull();
      expect(name).toHaveValue("web");
      expect(screen.queryByText(/^New field:/)).toBeNull();
      fireEvent.change(rateInput("web"), { target: { value: "0.01" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
      expect(rateInput("web")).toHaveAccessibleDescription(
        "No field reads this key",
      );
      expect(mutateAsync).not.toHaveBeenCalled();

      fireEvent.focus(name);
      fireEvent.click(
        screen.getByRole("option", { name: /Add “web” as a new field/ }),
      );
      expect(
        screen.getByRole("dialog", { name: "New field" }),
      ).toBeInTheDocument();
    });

    it("turns a token price picked from the list into its token row", () => {
      withRates();
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      addPrice("cache");
      fireEvent.click(screen.getByRole("option", { name: /Cache write/ }));

      expect(priceInput("Cache write")).toBeInTheDocument();
      expect(screen.queryAllByTestId("custom-rate-line")).toHaveLength(0);
    });

    it("closes the suggestions on Escape and keeps the drawer open", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      const name = addPrice("web");
      expect(screen.getByRole("listbox")).toBeInTheDocument();
      fireEvent.keyDown(name, { key: "Escape" });

      await waitFor(() => expect(screen.queryByRole("listbox")).toBeNull());
      expect(name).toBeInTheDocument();
      expect(screen.queryByText("Discard your changes?")).toBeNull();
    });

    it("refuses a typed key the backend would, before saving", () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      addPrice("prompt_tokens");
      const option = screen.getByRole("option", {
        name: /Add “prompt_tokens” as a new field/,
      });
      expect(option).toHaveAttribute("aria-disabled", "true");
      expect(option).toHaveTextContent(/already bills this key as tokens/);
      fireEvent.change(rateInput("Prompt tokens"), { target: { value: "1" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(rateInput("Prompt tokens")).toHaveAccessibleDescription(
        "Opik already bills this key as tokens, so a field on it would bill them twice",
      );
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("says a new key would pass the organization's field limit", () => {
      withRates();
      catalogState.current = catalogOfList({
        ...shownList(),
        fields: Array.from({ length: 50 }, (_, index) => ({
          ...WEB_SEARCH,
          id: `field-${index}`,
          field_key: index
            ? `${WEB_SEARCH.field_key}_${index}`
            : WEB_SEARCH.field_key,
          label: index ? `Web searches ${index}` : WEB_SEARCH.label,
        })),
      });
      renderTab(ADMIN);

      openRow("gpt-4o");
      addPrice("platform_fee");

      expect(
        screen.getByRole("option", {
          name: /Add “platform_fee” as a new field/,
        }),
      ).toHaveTextContent(
        "Your organization has 50 custom fields, the most allowed. Pick one of them, or free one up by removing its rates from every model.",
      );
    });

    it("shows the backend's problem with a new field next to its rate", async () => {
      withRates();
      mutateAsync.mockRejectedValue({
        response: {
          status: 422,
          data: {
            errors: [
              {
                row: null,
                field: "fields[1].field_key",
                code: "reserved_key",
                message: "'tool_tokens' is already billed as tokens",
              },
            ],
            warnings: [],
          },
        },
      });
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.blur(addPrice("tool_tokens"));
      fireEvent.change(rateInput("Tool tokens"), { target: { value: "3" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        await within(rateLine("Tool tokens")).findByText(
          "'tool_tokens' is already billed as tokens",
        ),
      ).toBeVisible();
      expect(
        screen.getAllByText("'tool_tokens' is already billed as tokens"),
      ).toHaveLength(1);
    });

    it("doesn't save a price left empty, and asks for a name on a rate with none", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      addPrice();
      fireEvent.change(rateInput("Web searches"), { target: { value: "" } });
      expect(rateLine("Web searches")).toHaveTextContent("= not billed");
      await saveDrawer();
      expect(sentRows()[0].custom_rates).toEqual([]);

      mutateAsync.mockClear();
      openRow("gpt-4o");
      addPrice();
      fireEvent.change(rateInput("this price"), { target: { value: "2" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(rateInput("this price")).toHaveAccessibleDescription(
        "Every price needs a name",
      );
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("refuses a rate of 0", () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(rateInput("Web searches"), { target: { value: "0" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(rateInput("Web searches")).toHaveAttribute("aria-invalid", "true");
      expect(rateInput("Web searches")).toHaveAccessibleDescription(
        "Must be above 0. Leave it empty if this model doesn't charge for it",
      );
      expect(mutateAsync).not.toHaveBeenCalled();
    });

    it("keeps my added rate and takes their change to another rate when someone else saves", async () => {
      withRates();
      const view = renderTab(ADMIN);

      openRow("gpt-4o");
      addPrice("audio");
      fireEvent.click(
        screen.getByRole("option", { name: /Audio input tokens/ }),
      );
      fireEvent.change(rateInput("Audio input tokens"), {
        target: { value: "40" },
      });
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        version: loaded.version + 1,
        rows: [
          {
            ...loaded.rows[0],
            custom_rates: [{ field_key: "web_search_requests", rate: "12" }],
          },
          ...loaded.rows.slice(1),
        ],
      });
      view.rerender(tabTree(ADMIN));
      await saveDrawer();

      expect(sentRows()[0].custom_rates).toEqual([
        { field_key: "audio_input_tokens", rate: "40" },
        { field_key: "web_search_requests", rate: "12" },
      ]);
    });

    it("shows a rate's warning with the rates, still asking to save anyway", async () => {
      withRates();
      const message =
        "OpenAI usage doesn't report reasoning tokens on their own, so this rate bills nothing";
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          { row: 0, field: "custom_rates", code: "rate_never_bills", message },
        ]),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(rateInput("Web searches"), { target: { value: "11" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        await screen.findByRole("button", { name: "Save anyway" }),
      ).toBeVisible();
      expect(screen.getByTestId("custom-rate-warning")).toHaveTextContent(
        message,
      );
      expect(screen.queryByTestId("model-price-warnings")).toBeNull();
    });

    it("names a rate far from its saved one by its field's label and unit", async () => {
      withRates();
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 0,
            field: "custom_rates[0].rate",
            code: "far_from_saved",
            message:
              "The web_search_requests rate changed from 10 to 1500, over 3 times the saved rate",
          },
        ]),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(rateInput("Web searches"), {
        target: { value: "1500" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(
        await within(rateLine("Web searches")).findByTestId(
          "custom-rate-warning",
        ),
      ).toHaveTextContent(
        "Web searches changed from $10 to $1,500 per 1K requests, over 3 times the saved rate.",
      );
    });

    it("shows a rate's warning or problem under the rate it names", async () => {
      withRates();
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        rows: [
          {
            ...loaded.rows[0],
            custom_rates: [
              { field_key: "audio_input_tokens", rate: "40" },
              { field_key: "web_search_requests", rate: "10" },
            ],
          },
          ...loaded.rows.slice(1),
        ],
      });
      const warning =
        "'openai' usage doesn't report audio input tokens on their own, so this rate bills nothing";
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun, [
          {
            row: 0,
            field: "custom_rates",
            code: "rate_never_bills",
            message: warning,
          },
        ]),
      );
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(rateInput("Web searches"), { target: { value: "11" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      await screen.findByRole("button", { name: "Save anyway" });
      expect(
        within(rateLine("Audio input tokens")).getByTestId(
          "custom-rate-warning",
        ),
      ).toHaveTextContent(warning);
      expect(rateInput("Audio input tokens")).toHaveAccessibleDescription(
        warning,
      );
      expect(screen.getAllByTestId("custom-rate-warning")).toHaveLength(1);

      const problem = "No field reads 'web_search_requests'";
      mutateAsync.mockReset();
      mutateAsync.mockRejectedValue({
        response: {
          status: 422,
          data: {
            errors: [
              {
                row: 0,
                field: "custom_rates",
                code: "unknown_rate_field",
                message: problem,
              },
            ],
            warnings: [],
          },
        },
      });
      fireEvent.change(rateInput("Web searches"), { target: { value: "12" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(await within(rateLine("Web searches")).findByText(problem)).toBe(
        screen.getByText(problem),
      );
    });

    it("keeps Add price at 20 rates, turned off with the reason", async () => {
      const fees = Array.from({ length: 20 }, (_, i) => ({
        ...WEB_SEARCH,
        id: `fee-${i}`,
        field_key: `fee_${i}`,
        label: `Fee ${i}`,
      }));
      catalogState.current = catalogOfList({
        ...LIST,
        rows: [
          ...LIST.rows,
          {
            id: "fee-model-id",
            model: "fee-model",
            provider: "",
            kind: "fixed",
            input_price: "2",
            output_price: "10",
            cache_read_price: "1",
            cache_write_price: "3",
            custom_rates: fees.map((fee) => ({
              field_key: fee.field_key,
              rate: "1",
            })),
          },
        ],
        fields: fees,
        custom_rates_enabled: true,
      });
      renderTab(ADMIN);

      openRow("fee-model");
      const addButton = screen.getByRole("button", { name: "Add price" });
      expect(addButton).toBeDisabled();
      fireEvent.pointerMove(addButton.parentElement!, { pointerType: "mouse" });

      expect(
        await screen.findByRole("tooltip", {}, { timeout: 2000 }),
      ).toHaveTextContent("At most 20 custom rates");
    });

    it("says what was changed when closing with changes not saved", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.change(rateInput("Web searches"), { target: { value: "11" } });
      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
      expect(
        await screen.findByText(
          "The prices you changed here aren't saved yet.",
        ),
      ).toBeInTheDocument();
      fireEvent.click(screen.getByRole("button", { name: "Keep editing" }));
      fireEvent.change(rateInput("Web searches"), { target: { value: "10" } });
      fireEvent.change(screen.getByLabelText("Note"), {
        target: { value: "Renegotiated" },
      });
      fireEvent.click(screen.getByRole("button", { name: "Cancel" }));

      expect(
        await screen.findByText("The note you changed here isn't saved yet."),
      ).toBeInTheDocument();
    });

    it("removes a model's rate", async () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      fireEvent.click(
        screen.getByRole("button", { name: "Remove Web searches" }),
      );
      await saveDrawer();

      expect(sentRows()[0].custom_rates).toEqual([]);
      expect(mutateAsync.mock.lastCall![0].request.fields).toEqual([]);
    });

    describe("editing a field from a model's prices", () => {
      const editFieldOf = (label: string) =>
        fireEvent.click(
          within(rateLine(label)).getByRole("button", { name: "Edit field" }),
        );
      const popover = () =>
        screen.getByLabelText("Name").closest<HTMLElement>('[role="dialog"]')!;
      const sentFields = () => mutateAsync.mock.lastCall![0].request.fields;
      const pick = async (trigger: HTMLElement, option: string) => {
        fireEvent.keyDown(trigger, { key: "Enter" });
        fireEvent.click(await screen.findByRole("option", { name: option }));
      };

      it("renames a saved field for every model that rates it", async () => {
        withRates();
        const loaded = shownList();
        catalogState.current = catalogOfList({
          ...loaded,
          rows: [
            loaded.rows[0],
            {
              ...loaded.rows[1],
              custom_rates: [{ field_key: "web_search_requests", rate: "5" }],
            },
            ...loaded.rows.slice(2),
          ],
        });
        renderTab(ADMIN);

        openRow("gpt-4o");
        editFieldOf("Web searches");
        expect(screen.getByRole("dialog", { name: "Edit field" })).toBe(
          popover(),
        );
        expect(popover()).toHaveTextContent(/^Edit fieldweb_search_requests/);
        expect(popover()).toHaveTextContent("Changes it for all 2 models");
        expect(popover()).toHaveTextContent("Priced per1K requests");
        expect(within(popover()).queryAllByRole("combobox")).toHaveLength(0);
        fireEvent.change(screen.getByLabelText("Name"), {
          target: { value: " Searches " },
        });
        fireEvent.click(screen.getByRole("button", { name: "Done" }));
        expect(rateInput("Searches")).toBeInTheDocument();
        await saveDrawer();

        expect(sentFields()).toEqual([
          {
            field_key: "web_search_requests",
            label: "Searches",
            category: "request",
            unit: "request",
            rate_per: 1000,
          },
        ]);
      });

      it("sets what a new field is priced per before it's saved", async () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.blur(addPrice("tool_calls"));
        expect(popover()).toHaveTextContent(
          "Only this model reuses this field",
        );
        await pick(screen.getByLabelText("Amount"), "1K");
        await pick(screen.getByLabelText("Unit"), "requests");
        fireEvent.click(screen.getByRole("button", { name: "Done" }));
        fireEvent.change(rateInput("Tool calls"), { target: { value: "3" } });
        expect(rateLine("Tool calls")).toHaveTextContent("/1K requests");
        await saveDrawer();

        expect(sentFields()).toContainEqual({
          field_key: "tool_calls",
          label: "Tool calls",
          category: "request",
          unit: "request",
          rate_per: 1000,
        });
      });

      it("keeps the editor's changes on a click outside, and drops them on Escape", async () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.blur(addPrice("tool_calls"));
        await pick(screen.getByLabelText("Amount"), "1K");
        await act(() => new Promise((resolve) => setTimeout(resolve, 0)));
        fireEvent.pointerDown(rateInput("Tool calls"));
        fireEvent.click(rateInput("Tool calls"));

        await waitFor(() =>
          expect(
            screen.queryByRole("dialog", { name: "New field" }),
          ).toBeNull(),
        );
        expect(rateLine("Tool calls")).toHaveTextContent("/1K units");

        fireEvent.click(
          screen.getByRole("button", { name: "Priced per: 1K units" }),
        );
        await pick(screen.getByLabelText("Amount"), "1M");
        fireEvent.keyDown(screen.getByLabelText("Name"), { key: "Escape" });

        await waitFor(() =>
          expect(
            screen.queryByRole("dialog", { name: "New field" }),
          ).toBeNull(),
        );
        expect(rateLine("Tool calls")).toHaveTextContent("/1K units");
      });

      it("opens a new field's editor once, as soon as its key is typed", () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        const name = addPrice("tool_calls");
        fireEvent.blur(name);
        expect(
          screen.getByRole("dialog", { name: "New field" }),
        ).toBeInTheDocument();
        expect(screen.getByLabelText("Name")).toHaveValue("Tool calls");
        expect(popover()).toHaveTextContent(/^New fieldtool_calls/);
        fireEvent.click(
          within(popover()).getByRole("button", { name: "Cancel" }),
        );
        fireEvent.blur(name);

        expect(screen.queryByRole("dialog", { name: "New field" })).toBeNull();
      });

      it("opens the editor from the unit next to a rate, fixed for a saved field", () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        fireEvent.click(
          screen.getByRole("button", { name: "Priced per: 1K requests" }),
        );

        expect(popover()).toHaveTextContent("Priced per1K requests");
        expect(screen.queryByLabelText("Unit")).toBeNull();
      });

      it("offers no edit on a built-in field", () => {
        withRates();
        const loaded = shownList();
        catalogState.current = catalogOfList({
          ...loaded,
          rows: [
            {
              ...loaded.rows[0],
              custom_rates: [
                { field_key: "web_search_requests", rate: "10" },
                { field_key: "audio_input_tokens", rate: "40" },
              ],
            },
            ...loaded.rows.slice(1),
          ],
        });
        renderTab(ADMIN);

        openRow("gpt-4o");

        expect(
          within(rateLine("Audio input tokens")).queryByRole("button", {
            name: "Edit field",
          }),
        ).toBeNull();
        expect(
          within(rateLine("Web searches")).getByRole("button", {
            name: "Edit field",
          }),
        ).toBeInTheDocument();
      });

      it("offers no edit to someone who can't change prices", () => {
        withRates();
        renderTab({ ...ADMIN, canEdit: false });

        openRow("gpt-4o");

        expect(screen.queryByRole("button", { name: "Edit field" })).toBeNull();
      });

      it("takes Enter in the name as Done", () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        editFieldOf("Web searches");
        const name = screen.getByLabelText("Name");
        fireEvent.change(name, { target: { value: "Searches" } });
        fireEvent.keyDown(name, { key: "Enter" });

        expect(rateInput("Searches")).toBeInTheDocument();
      });

      it("won't take an empty name", () => {
        withRates();
        renderTab(ADMIN);

        openRow("gpt-4o");
        editFieldOf("Web searches");
        fireEvent.change(screen.getByLabelText("Name"), {
          target: { value: "  " },
        });

        expect(screen.getByRole("button", { name: "Done" })).toBeDisabled();
      });
    });

    it("drops a field once the only model rating it is deleted", async () => {
      withRates();
      const loaded = shownList();
      catalogState.current = catalogOfList({
        ...loaded,
        fields: [
          ...(loaded.fields ?? []),
          {
            field_key: "api_calls",
            label: "Api calls",
            category: "other",
            unit: "unit",
            rate_per: 1,
          },
        ],
        rows: [
          loaded.rows[0],
          {
            ...loaded.rows[1],
            custom_rates: [{ field_key: "api_calls", rate: "0.002" }],
          },
          ...loaded.rows.slice(2),
        ],
      });
      mutateAsync.mockImplementation(async ({ dryRun }) =>
        replaceResult(dryRun),
      );
      renderTab(ADMIN);

      fireEvent.click(
        screen.getByRole("button", { name: "Delete: acme-llama-70b" }),
      );
      fireEvent.click(
        await screen.findByRole("button", { name: "Delete model" }),
      );
      await waitFor(() => expect(mutateAsync).toHaveBeenCalled());

      expect(
        mutateAsync.mock.lastCall![0].request.fields.map(
          (field: { field_key: string }) => field.field_key,
        ),
      ).toEqual(["web_search_requests"]);
    });

    it("links a rate's problem to the rate", () => {
      withRates();
      renderTab(ADMIN);

      openRow("gpt-4o");
      const rate = rateInput("Web searches");
      fireEvent.change(rate, { target: { value: "abc" } });
      fireEvent.click(screen.getByRole("button", { name: "Save changes" }));

      expect(rate).toHaveAttribute("aria-invalid", "true");
      expect(rate).toHaveAccessibleDescription(
        "Type a plain number, like 0.01",
      );
    });

    it("adds only token prices, from their own picker, while custom rates are off", () => {
      withRates(false);
      renderTab(ADMIN);

      openRow("acme-llama-70b");
      fireEvent.click(screen.getByRole("button", { name: "Add price" }));

      expect(priceInput("Cache read")).toBeInTheDocument();
      expect(
        screen.queryByRole("combobox", { name: "Field or usage key" }),
      ).toBeNull();
      expect(screen.queryAllByTestId("custom-rate-line")).toHaveLength(0);
    });

    it("imports a file's custom rates, adding a field for a new key in the same save", async () => {
      withRates();
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun),
        updated: [{ before: shownList().rows[0], after: request.rows[0] }],
        fields_created: [request.fields[1]],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.click(screen.getByText("File format"));
      expect(screen.getByTestId("batch-update-format")).toHaveTextContent(
        'Custom rates are keyed by usage key. In a LiteLLM file they\'re per one unit, like its token prices: "custom_rates": {"web_search_requests": 0.01} is $0.01 per request. In a CSV, a cell like web_search_requests=10/1000; image_count=0.04 is in dollars per the number after the slash (rate_per in Export\'s JSON), or per the unit its field is quoted in. A key with no field yet adds one, counted in the unit custom_rate_units gives it, like clip_seconds=second, or else in one read from its name.',
      );
      expect(
        Array.from(
          screen
            .getByTestId("batch-update-format")
            .querySelectorAll("p > code"),
        )
          .map((key) => key.textContent)
          .filter((key) => key?.startsWith("custom_")),
      ).toEqual([
        "custom_rates",
        "custom_rate_units",
        "custom_rates",
        "custom_rate_units",
      ]);
      fireEvent.change(screen.getByRole("textbox"), {
        target: {
          value: JSON.stringify({
            "gpt-4o": {
              litellm_provider: "openai",
              input_cost_per_token: 0.000002,
              custom_rates: { web_search_requests: 0.012, platform_fee: 0.5 },
            },
          }),
        },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      const preview = await screen.findByTestId("batch-preview");
      expect(preview).toHaveTextContent(
        "Added field Platform fee (platform_fee), quoted per unit",
      );
      expect(preview).toHaveTextContent(
        "rate platform_fee not set → $0.5 per unit",
      );
      expect(preview).toHaveTextContent(
        "rate web_search_requests $10 → $12 per 1K requests",
      );
      const { request } = mutateAsync.mock.lastCall![0];
      expect(request.fields).toEqual([
        {
          field_key: "web_search_requests",
          label: "Web searches",
          category: "request",
          unit: "request",
          rate_per: 1000,
        },
        {
          field_key: "platform_fee",
          label: "Platform fee",
          category: "other",
          unit: "unit",
          rate_per: 1,
        },
      ]);
      expect(request.rows[0].custom_rates).toEqual([
        { field_key: "platform_fee", rate: "0.5" },
        { field_key: "web_search_requests", rate: "12" },
      ]);
    });

    it("adds a field from a CSV in the unit its custom_rate_units cell gives", async () => {
      withRates();
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun),
        created: [request.rows.at(-1)],
        fields_created: [request.fields.at(-1)],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: {
          value: [
            "model,provider,input_price_per_1m,custom_rates,custom_rate_units",
            "clip-model,acme,1,crqa_batch_secs=0.5/60,crqa_batch_secs=seconds",
          ].join("\n"),
        },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "Added field Crqa batch secs (crqa_batch_secs), quoted per 60 seconds",
      );
    });

    it("imports LiteLLM's own audio price and lists a price it can't import among the checks", async () => {
      withRates();
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun),
        updated: [{ before: shownList().rows[0], after: request.rows[0] }],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: {
          value: JSON.stringify({
            "gpt-4o": {
              litellm_provider: "openai",
              input_cost_per_token: 0.000002,
              input_cost_per_audio_token: 0.00004,
              search_context_cost_per_query: {
                search_context_size_medium: 0.035,
              },
            },
          }),
        },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(
        await screen.findByTestId("batch-preview-warnings"),
      ).toHaveTextContent(
        "gpt-4o: search_context_cost_per_query isn't imported; Opik can't price it from a LiteLLM file.",
      );
      expect(
        mutateAsync.mock.lastCall![0].request.rows[0].custom_rates,
      ).toEqual([
        { field_key: "audio_input_tokens", rate: "40" },
        { field_key: "web_search_requests", rate: "10" },
      ]);
    });

    it("lists the fields a batch update removes", async () => {
      withRates();
      mutateAsync.mockImplementation(async ({ dryRun, request }) => ({
        ...replaceResult(dryRun),
        updated: [{ before: shownList().rows[0], after: request.rows[0] }],
        fields_deleted: [WEB_SEARCH],
      }));
      renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
      fireEvent.change(screen.getByRole("textbox"), {
        target: {
          value: JSON.stringify({
            "gpt-4o": {
              litellm_provider: "openai",
              input_cost_per_token: 0.0000019,
            },
          }),
        },
      });
      fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));

      expect(await screen.findByTestId("batch-preview")).toHaveTextContent(
        "Removed field Web searches (web_search_requests)",
      );
    });

    it("keeps fields and rates out of history while custom rates are off", async () => {
      const entries = (enabled: boolean) => {
        withRates(enabled);
        historyState.current = {
          data: {
            pages: [
              {
                ...HISTORY,
                content: [
                  {
                    list_version: 5,
                    row_id: "field-1",
                    entity: "field",
                    action: "created",
                    after_field: WEB_SEARCH,
                    created_at: "2026-11-02T10:00:00Z",
                    created_by: "maria",
                  },
                  {
                    list_version: 5,
                    row_id: "row-1",
                    action: "updated",
                    before: LIST.rows[0],
                    after: {
                      ...LIST.rows[0],
                      input_price: "1.9",
                      custom_rates: [
                        { field_key: "web_search_requests", rate: "10" },
                      ],
                    },
                    created_at: "2026-11-02T10:00:00Z",
                    created_by: "maria",
                  },
                  {
                    list_version: 4,
                    row_id: "row-2",
                    action: "updated",
                    before: LIST.rows[1],
                    after: {
                      ...LIST.rows[1],
                      custom_rates: [
                        { field_key: "web_search_requests", rate: "5" },
                      ],
                    },
                    created_at: "2026-11-01T12:00:00Z",
                    created_by: "maria",
                  },
                ],
              },
            ],
          },
          hasNextPage: false,
          fetchNextPage,
          isFetchingNextPage: false,
        };
      };
      entries(false);
      const view = renderTab(ADMIN);

      fireEvent.click(screen.getByRole("button", { name: "History" }));
      const sheet = await screen.findByTestId("model-price-history");
      expect(sheet).toHaveTextContent("input 2 → 1.9");
      expect(sheet).not.toHaveTextContent("Web searches");
      expect(sheet).not.toHaveTextContent("web_search_requests");
      expect(within(sheet).queryByText("v4")).toBeNull();

      entries(true);
      view.rerender(tabTree(ADMIN));
      expect(sheet).toHaveTextContent("added field Web searches");
      expect(sheet).toHaveTextContent("rate web_search_requests not set → 10");
    });
  });
});
