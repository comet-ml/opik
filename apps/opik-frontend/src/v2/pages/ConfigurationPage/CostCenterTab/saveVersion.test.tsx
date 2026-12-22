import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { TooltipProvider } from "@/ui/tooltip";
import { ModelPricesAccessProvider } from "@/contexts/ModelPricesAccessContext";
import type { ModelPriceReplace, ModelPriceRow } from "@/lib/model-prices";

const { get, put } = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn() }));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { get, put } };
});

vi.mock("@/ui/use-toast", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useToast: () => ({ toasts: [], toast: vi.fn(), dismiss: vi.fn() }),
}));

// The real CodeMirror editor does not mount under this environment, so a textarea stands in for it.
vi.mock("@uiw/react-codemirror", () => ({
  default: ({
    value,
    onChange,
  }: {
    value: string;
    onChange: (value: string) => void;
  }) => (
    <textarea
      value={value}
      onChange={(event) => onChange(event.target.value)}
    />
  ),
}));

vi.mock("@/shared/DataTable/useCustomRowClick", () => ({
  default: () => (_event: unknown, onClick: () => void) => onClick(),
}));

vi.mock("@tanstack/react-router", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  useBlocker: () => ({ status: "idle", proceed: vi.fn(), reset: vi.fn() }),
}));

import CostCenterTab from "./CostCenterTab";

// Long enough for a second save to be started while the catalog reload after the first is still on its way.
const RELOAD_MS = 150;

type Server = { version: number; rows: ModelPriceRow[]; sent: number[] };

const server: Server = { version: 1, rows: [], sent: [] };

const priced = (model: string, input: string): ModelPriceRow => ({
  id: `row-${model}`,
  model,
  provider: "acme",
  kind: "fixed",
  input_price: input,
  output_price: "1",
});

const catalogOf = ({ version, rows }: Server) => ({
  version,
  entries: rows.map((row) => ({
    model: row.model,
    provider: row.provider,
    type: "custom",
    mode: null,
    built_in: null,
    prices: {
      input_price: row.input_price ?? null,
      output_price: row.output_price ?? null,
      cache_read_price: null,
      cache_write_price: null,
    },
    alias_prices: null,
    row,
  })),
});

const inputOf = (model: string) =>
  server.rows.find((row) => row.model === model)?.input_price;

// Refuses a save on a version that is no longer the latest, as the backend does.
const answerReplace = async (
  _url: string,
  request: ModelPriceReplace,
  { params }: { params: { dry_run: boolean } },
) => {
  server.sent.push(request.expected_version);
  if (request.expected_version !== server.version) {
    throw { response: { status: 409, data: {} } };
  }
  const updated = request.rows.flatMap((row) => {
    const before = server.rows.find((saved) => saved.model === row.model);
    return before && before.input_price !== row.input_price
      ? [{ before, after: row }]
      : [];
  });
  const result = {
    created: [],
    updated,
    deleted: [],
    unchanged: request.rows.length - updated.length,
    warnings: [],
  };
  if (params.dry_run) {
    return { data: { ...result, version: server.version, saved: false } };
  }
  server.version += 1;
  server.rows = request.rows.map((row) => ({ ...row, id: `row-${row.model}` }));
  return { data: { ...result, version: server.version, saved: true } };
};

const answerGet = (url: string) => {
  if (url.endsWith("/catalog")) {
    const catalog = catalogOf(server);
    return new Promise((resolve) =>
      setTimeout(() => resolve({ data: catalog }), RELOAD_MS),
    );
  }
  return Promise.resolve({
    data: { page: 1, size: 1000, total: 0, content: [] },
  });
};

const renderTab = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <QueryParamProvider adapter={WindowHistoryAdapter}>
        <TooltipProvider>
          <ModelPricesAccessProvider
            value={{
              canEdit: true,
              isPending: false,
              organizationName: "Acme",
            }}
          >
            <CostCenterTab />
          </ModelPricesAccessProvider>
        </TooltipProvider>
      </QueryParamProvider>
    </QueryClientProvider>,
  );
};

const rowOf = (model: string) =>
  Array.from(
    document.querySelectorAll<HTMLElement>("tbody tr[data-row-id]"),
  ).find((row) => row.querySelectorAll("td")[1]?.textContent === model)!;

const isDrawerClosed = () =>
  expect(screen.queryByRole("button", { name: "Save changes" })).toBeNull();

const saveInDrawer = async (model: string, input: string) => {
  fireEvent.click(rowOf(model));
  fireEvent.change(
    screen.getByRole("textbox", { name: "Input price per 1M tokens" }),
    { target: { value: input } },
  );
  fireEvent.click(screen.getByRole("button", { name: "Save changes" }));
  await waitFor(isDrawerClosed, { timeout: 2000 });
};

const saveBatch = async (csv: string) => {
  fireEvent.click(screen.getByRole("button", { name: /Batch update/ }));
  fireEvent.change(screen.getByRole("textbox"), { target: { value: csv } });
  fireEvent.click(screen.getByRole("button", { name: "Preview changes" }));
  const save = await screen.findByRole(
    "button",
    { name: "Save 1 change" },
    { timeout: 2000 },
  );
  await waitFor(() => expect(save).toBeEnabled(), { timeout: 2000 });
  fireEvent.click(save);
  await waitFor(
    () => expect(screen.queryByText("Batch update prices")).toBeNull(),
    { timeout: 2000 },
  );
};

describe("a save right after another", () => {
  beforeEach(() => {
    window.history.replaceState({}, "", "/");
    window.localStorage.clear();
    window.localStorage.setItem("cost-center:type-default-applied", "true");
    server.version = 1;
    server.rows = [priced("acme-a", "1"), priced("acme-b", "1")];
    server.sent = [];
    get.mockReset().mockImplementation(answerGet);
    put.mockReset().mockImplementation(answerReplace);
  });

  it("sends a second drawer save on the version the first one made, keeping the first", async () => {
    renderTab();
    await screen.findByText("acme-a", {}, { timeout: 2000 });
    const shown: string[] = [];
    // Records every added node, so text shown for a moment between two commits is caught too.
    const observer = new MutationObserver((records) =>
      records.forEach((record) =>
        record.addedNodes.forEach((node) => shown.push(node.textContent ?? "")),
      ),
    );
    observer.observe(document.body, { childList: true, subtree: true });

    await saveInDrawer("acme-a", "2");
    await saveInDrawer("acme-b", "3");
    observer.disconnect();

    expect(server.sent).toEqual([1, 1, 2, 2]);
    expect([inputOf("acme-a"), inputOf("acme-b")]).toEqual(["2", "3"]);
    expect(shown.filter((text) => text.includes("Someone else"))).toEqual([]);
  });

  it("sends a second batch update on the version the first one made, keeping the first", async () => {
    renderTab();
    await screen.findByText("acme-a", {}, { timeout: 2000 });

    await saveBatch("model,provider,input_price_per_1m\nacme-a,acme,2");
    await saveBatch("model,provider,input_price_per_1m\nacme-b,acme,3");

    expect(server.sent).toEqual([1, 1, 2, 2]);
    expect([inputOf("acme-a"), inputOf("acme-b")]).toEqual(["2", "3"]);
  });
});
