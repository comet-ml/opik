import React from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { USER_API_KEY_KEY } from "@/api/api";
import usePluginsStore from "@/store/PluginsStore";
import useUserApiKey, { useFetchUserApiKey } from "./useUserApiKey";

const wrapperFor = (queryClient: QueryClient) => {
  const Wrapper = ({ children }: { children: React.ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
  return Wrapper;
};

const givenPlugin = (getUserApiKey: (() => Promise<string>) | null) =>
  usePluginsStore.setState({ getUserApiKey });

describe("useUserApiKey", () => {
  afterEach(() => {
    givenPlugin(null);
  });

  it("has no key without the Comet plugin", () => {
    const { result } = renderHook(() => useUserApiKey(), {
      wrapper: wrapperFor(new QueryClient()),
    });

    expect(result.current).toBe("");
  });

  it("loads the key from the plugin once a component asks for it", async () => {
    const getUserApiKey = vi.fn().mockResolvedValue("the-key");
    givenPlugin(getUserApiKey);
    const queryClient = new QueryClient();

    expect(getUserApiKey).not.toHaveBeenCalled();

    const wrapper = wrapperFor(queryClient);
    const first = renderHook(() => useUserApiKey(), { wrapper });
    const second = renderHook(() => useUserApiKey(), { wrapper });

    await waitFor(() => expect(first.result.current).toBe("the-key"));
    expect(second.result.current).toBe("the-key");
    expect(getUserApiKey).toHaveBeenCalledTimes(1);
  });

  it("shows no key once reloading it fails", async () => {
    const getUserApiKey = vi
      .fn()
      .mockResolvedValueOnce("the-key")
      .mockRejectedValueOnce(new Error("unavailable"));
    givenPlugin(getUserApiKey);
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });

    const { result } = renderHook(() => useUserApiKey(), {
      wrapper: wrapperFor(queryClient),
    });
    await waitFor(() => expect(result.current).toBe("the-key"));

    await queryClient.refetchQueries({ queryKey: [USER_API_KEY_KEY] });

    await waitFor(() => expect(result.current).toBe(""));
  });
});

describe("useFetchUserApiKey", () => {
  afterEach(() => {
    givenPlugin(null);
  });

  it("gives no key without the Comet plugin", async () => {
    const { result } = renderHook(() => useFetchUserApiKey(), {
      wrapper: wrapperFor(new QueryClient()),
    });

    await expect(result.current()).resolves.toBe("");
  });

  it("loads the key only when called", async () => {
    const getUserApiKey = vi.fn().mockResolvedValue("the-key");
    givenPlugin(getUserApiKey);

    const { result } = renderHook(() => useFetchUserApiKey(), {
      wrapper: wrapperFor(new QueryClient()),
    });

    expect(getUserApiKey).not.toHaveBeenCalled();
    await expect(result.current()).resolves.toBe("the-key");
    expect(getUserApiKey).toHaveBeenCalledTimes(1);
  });

  it("reads the current key on every call", async () => {
    const getUserApiKey = vi
      .fn()
      .mockResolvedValueOnce("first-key")
      .mockResolvedValueOnce("second-key");
    givenPlugin(getUserApiKey);

    const { result } = renderHook(() => useFetchUserApiKey(), {
      wrapper: wrapperFor(new QueryClient()),
    });

    await expect(result.current()).resolves.toBe("first-key");
    await expect(result.current()).resolves.toBe("second-key");
  });
});

describe("user API key cache", () => {
  afterEach(() => {
    givenPlugin(null);
  });

  it("is emptied once no component uses the key", async () => {
    givenPlugin(vi.fn().mockResolvedValue("the-key"));
    const queryClient = new QueryClient();

    const { result, unmount } = renderHook(() => useUserApiKey(), {
      wrapper: wrapperFor(queryClient),
    });
    await waitFor(() => expect(result.current).toBe("the-key"));

    unmount();

    await waitFor(() =>
      expect(queryClient.getQueryData([USER_API_KEY_KEY])).toBeUndefined(),
    );
  });
});
