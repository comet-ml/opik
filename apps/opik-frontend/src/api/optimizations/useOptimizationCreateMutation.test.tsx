import React from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import usePluginsStore from "@/store/PluginsStore";
import useOptimizationCreateMutation from "./useOptimizationCreateMutation";

const api = vi.hoisted(() => ({ post: vi.fn() }));

vi.mock("@/api/api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/api/api")>()),
  default: api,
}));

const renderMutation = () =>
  renderHook(() => useOptimizationCreateMutation(), {
    wrapper: ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={new QueryClient()}>
        {children}
      </QueryClientProvider>
    ),
  });

describe("useOptimizationCreateMutation", () => {
  beforeEach(() => {
    api.post.mockReset();
    api.post.mockResolvedValue({ headers: { location: "/optimizations/1" } });
  });

  afterEach(() => {
    usePluginsStore.setState({ getUserApiKey: null });
  });

  it("sends the user's API key, loaded when the run is created", async () => {
    const getUserApiKey = vi.fn().mockResolvedValue("the-key");
    usePluginsStore.setState({ getUserApiKey });

    const { result } = renderMutation();
    expect(getUserApiKey).not.toHaveBeenCalled();

    await result.current.mutateAsync({ optimization: { name: "run" } });

    expect(api.post).toHaveBeenCalledWith(
      expect.any(String),
      { name: "run" },
      { headers: { opikApiKey: "the-key" } },
    );
  });

  it("sends no key header without the Comet plugin", async () => {
    const { result } = renderMutation();

    await result.current.mutateAsync({ optimization: { name: "run" } });

    expect(api.post).toHaveBeenCalledWith(
      expect.any(String),
      { name: "run" },
      { headers: {} },
    );
  });
});
