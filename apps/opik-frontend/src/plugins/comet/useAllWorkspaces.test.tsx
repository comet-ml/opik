import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import useAllWorkspaces from "./useAllWorkspaces";

const api = vi.hoisted(() => ({ get: vi.fn() }));

vi.mock("./api", () => ({ default: api }));

const own = { workspaceId: "1", workspaceName: "own" };
const joined = { workspaceId: "2", workspaceName: "joined" };

const renderAllWorkspaces = (queryClient: QueryClient) =>
  renderHook(() => useAllWorkspaces({ enabled: true }), {
    wrapper: ({ children }: { children: React.ReactNode }) => (
      <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    ),
  });

describe("useAllWorkspaces", () => {
  beforeEach(() => {
    api.get.mockReset();
  });

  it("lists a joined workspace when the lite list is unavailable", async () => {
    const queryClient = new QueryClient();
    let memberOf = [own];
    api.get.mockImplementation((url: string, config?: { params?: object }) => {
      if (url === "/workspaces/lite") return Promise.reject(new Error("404"));
      if (url === "/organizations") return Promise.resolve({ data: [] });
      // the admin-organization workspaces are asked for per organization
      const perOrganization =
        config?.params && "organizationId" in config.params;
      return Promise.resolve({ data: perOrganization ? [] : memberOf });
    });

    const { result } = renderAllWorkspaces(queryClient);
    await waitFor(() => expect(result.current.data).toEqual([own]));

    memberOf = [own, joined];
    queryClient.invalidateQueries({ queryKey: ["user-invited-workspaces"] });

    await waitFor(() => expect(result.current.data).toEqual([own, joined]));
  });

  it("lists a workspace joined after the list was first loaded", async () => {
    const queryClient = new QueryClient();
    api.get.mockResolvedValueOnce({ data: [own] });

    const { result } = renderAllWorkspaces(queryClient);
    await waitFor(() => expect(result.current.data).toEqual([own]));

    api.get.mockResolvedValueOnce({ data: [own, joined] });
    queryClient.invalidateQueries({ queryKey: ["user-workspaces-lite"] });

    await waitFor(() => expect(result.current.data).toEqual([own, joined]));
  });
});
