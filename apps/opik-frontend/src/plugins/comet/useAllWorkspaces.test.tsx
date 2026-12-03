import React from "react";
import { describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import useAllWorkspaces from "./useAllWorkspaces";

const api = vi.hoisted(() => ({ get: vi.fn() }));

vi.mock("./api", () => ({ default: api }));

const own = { workspaceId: "1", workspaceName: "own" };
const joined = { workspaceId: "2", workspaceName: "joined" };

describe("useAllWorkspaces", () => {
  it("lists a workspace joined after the list was first loaded", async () => {
    const queryClient = new QueryClient();
    api.get.mockResolvedValueOnce({ data: [own] });

    const { result } = renderHook(() => useAllWorkspaces({ enabled: true }), {
      wrapper: ({ children }: { children: React.ReactNode }) => (
        <QueryClientProvider client={queryClient}>
          {children}
        </QueryClientProvider>
      ),
    });
    await waitFor(() => expect(result.current.data).toEqual([own]));

    api.get.mockResolvedValueOnce({ data: [own, joined] });
    queryClient.invalidateQueries({ queryKey: ["user-workspaces-lite"] });

    await waitFor(() => expect(result.current.data).toEqual([own, joined]));
  });
});
