import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import useModelPriceResolveBatch, {
  RESOLVE_BATCH_SIZE,
} from "./useModelPriceResolveBatch";

const { post } = vi.hoisted(() => ({ post: vi.fn() }));

vi.mock("@/api/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/api/api")>();
  return { ...actual, default: { post } };
});

const requests = (count: number) =>
  Array.from({ length: count }, (_, index) => ({
    model: "gpt-4o",
    provider: "openai",
    usage: { prompt_tokens: index },
  }));

const renderBatch = (count: number, enabled = true) =>
  renderHook(() => useModelPriceResolveBatch(requests(count), { enabled }), {
    wrapper: ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider
        client={
          new QueryClient({ defaultOptions: { queries: { retry: false } } })
        }
      >
        {children}
      </QueryClientProvider>
    ),
  });

describe("useModelPriceResolveBatch", () => {
  beforeEach(() => {
    post.mockReset();
    post.mockImplementation(
      async (_url: string, body: { items: { usage: object }[] }) => ({
        data: { items: body.items.map((item) => ({ usage: item.usage })) },
      }),
    );
  });

  it("asks in chunks the backend accepts and answers in request order", async () => {
    const { result } = renderBatch(RESOLVE_BATCH_SIZE + 5);

    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(post).toHaveBeenCalledTimes(2);
    expect(post.mock.calls[0][0]).toBe(
      "/v1/private/model-prices/resolve/batch",
    );
    expect(post.mock.calls[0][1].items).toHaveLength(RESOLVE_BATCH_SIZE);
    expect(post.mock.calls[1][1].items).toHaveLength(5);
    expect(result.current.data).toHaveLength(RESOLVE_BATCH_SIZE + 5);
    expect(result.current.data?.[RESOLVE_BATCH_SIZE]).toEqual({
      usage: { prompt_tokens: RESOLVE_BATCH_SIZE },
    });
  });

  it("asks nothing when it isn't needed", () => {
    renderBatch(3, false);

    expect(post).not.toHaveBeenCalled();
  });

  it("gives no partial answer when a chunk fails", async () => {
    post.mockRejectedValueOnce(new Error("boom"));

    const { result } = renderBatch(RESOLVE_BATCH_SIZE + 1);

    await waitFor(() => expect(result.current.isError).toBe(true));
    expect(result.current.data).toBeUndefined();
  });
});
