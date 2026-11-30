import React from "react";
import { describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import useBuiltInPrices from "./useBuiltInPrices";

vi.mock("@/data/model_prices_and_context_window.json", () => ({
  default: {
    "openrouter/deepseek/deepseek-v4-pro": {
      litellm_provider: "openrouter",
      input_cost_per_token: 9e-7,
    },
    "gpt-5": { litellm_provider: "openai", input_cost_per_token: 1.25e-6 },
  },
}));

vi.mock("@/data/model_prices_openrouter.json", () => ({
  default: {
    "openrouter/deepseek/deepseek-v4-pro": {
      litellm_provider: "openrouter",
      input_cost_per_token: 1.28e-6,
    },
    "openrouter/aion-labs/aion-2.0": {
      litellm_provider: "openrouter",
      input_cost_per_token: 8e-7,
    },
  },
}));

describe("useBuiltInPrices", () => {
  it("lists OpenRouter's models and prices from its own file, as the backend does", async () => {
    const queryClient = new QueryClient();
    const { result } = renderHook(() => useBuiltInPrices(), {
      wrapper: ({ children }: { children: React.ReactNode }) => (
        <QueryClientProvider client={queryClient}>
          {children}
        </QueryClientProvider>
      ),
    });

    // The hook imports both price files on first use, which can pass the 1 s
    // default on a busy test run.
    await waitFor(() => expect(result.current.isSuccess).toBe(true), {
      timeout: 5000,
    });
    expect(result.current.data).toEqual([
      {
        model: "openrouter/deepseek/deepseek-v4-pro",
        provider: "openrouter",
        input_price: "1.28",
      },
      { model: "gpt-5", provider: "openai", input_price: "1.25" },
      {
        model: "openrouter/aion-labs/aion-2.0",
        provider: "openrouter",
        input_price: "0.8",
      },
    ]);
  });
});
