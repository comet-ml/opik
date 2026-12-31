import React from "react";
import { vi } from "vitest";
import { renderHook } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api from "@/api/api";

export const WORKSPACE = "workspace";
export const PROJECT_ID = "project-id";
export const OPTIMIZATIONS_URL = `/v1/private/projects/${PROJECT_ID}/optimizations`;
export const COUNT_URL = `${OPTIMIZATIONS_URL}/count`;

export const apiGet = vi.spyOn(api, "get");

export const mockTotal = (total: number) =>
  apiGet.mockResolvedValue({ data: { content: [], sortable_by: [], total } });

export const optimizationsCalls = () =>
  apiGet.mock.calls
    .filter(([url]) => String(url).startsWith(OPTIMIZATIONS_URL))
    .map(([url, config]) => [url, config?.params]);

export const renderWithQueryClient = <T,>(hook: () => T) => {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: React.ReactNode }) => (
    <QueryClientProvider client={client}>{children}</QueryClientProvider>
  );
  return renderHook(hook, { wrapper });
};
