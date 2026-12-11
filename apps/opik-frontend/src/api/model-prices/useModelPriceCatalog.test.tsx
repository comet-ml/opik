import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import useModelPriceCatalog from "./useModelPriceCatalog";
import useModelPricesReplaceMutation from "./useModelPricesReplaceMutation";

const { get, put } = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn() }));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { get, put } };
});

const catalog = (version: number) => ({ version, entries: [] });

const request = { rows: [], expected_version: 3 };

const renderCatalogAndSave = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return renderHook(
    () => ({
      catalog: useModelPriceCatalog(),
      save: useModelPricesReplaceMutation(),
    }),
    {
      wrapper: ({ children }: { children: React.ReactNode }) => (
        <QueryClientProvider client={queryClient}>
          {children}
        </QueryClientProvider>
      ),
    },
  );
};

describe("useModelPriceCatalog", () => {
  beforeEach(() => {
    get.mockReset();
    put.mockReset();
  });

  it("reads the catalog from the model prices catalog endpoint", async () => {
    get.mockResolvedValueOnce({ data: catalog(3) });

    const { result } = renderCatalogAndSave();

    await waitFor(() =>
      expect(result.current.catalog.data).toEqual(catalog(3)),
    );
    expect(get).toHaveBeenCalledWith(
      "/v1/private/model-prices/catalog",
      expect.objectContaining({ signal: expect.anything() }),
    );
  });

  it("loads the catalog again after a save", async () => {
    get
      .mockResolvedValueOnce({ data: catalog(3) })
      .mockResolvedValueOnce({ data: catalog(4) });
    put.mockResolvedValueOnce({ data: { saved: true, version: 4 } });
    const { result } = renderCatalogAndSave();
    await waitFor(() => expect(result.current.catalog.data?.version).toBe(3));

    await act(() =>
      result.current.save.mutateAsync({ request, dryRun: false }),
    );

    await waitFor(() => expect(result.current.catalog.data?.version).toBe(4));
    expect(get).toHaveBeenCalledTimes(2);
  });

  it("keeps the catalog it has after a dry run", async () => {
    get.mockResolvedValueOnce({ data: catalog(3) });
    put.mockResolvedValueOnce({ data: { saved: false, version: 3 } });
    const { result } = renderCatalogAndSave();
    await waitFor(() => expect(result.current.catalog.data?.version).toBe(3));

    await act(() => result.current.save.mutateAsync({ request, dryRun: true }));

    expect(result.current.catalog.isFetching).toBe(false);
    expect(get).toHaveBeenCalledTimes(1);
  });
});
