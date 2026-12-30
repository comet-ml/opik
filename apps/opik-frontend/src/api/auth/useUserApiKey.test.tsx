import React from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { USER_API_KEY_KEY } from "@/api/api";
import usePluginsStore from "@/store/PluginsStore";
import useUserApiKey, {
  useFetchUserApiKey,
  useUserApiKeyState,
} from "./useUserApiKey";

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

  it("loads the key only once enabled", async () => {
    const getUserApiKey = vi.fn().mockResolvedValue("the-key");
    givenPlugin(getUserApiKey);

    const { result, rerender } = renderHook(
      ({ enabled }) => useUserApiKey({ enabled }),
      {
        wrapper: wrapperFor(new QueryClient()),
        initialProps: { enabled: false },
      },
    );

    expect(result.current).toBe("");
    expect(getUserApiKey).not.toHaveBeenCalled();

    rerender({ enabled: true });

    await waitFor(() => expect(result.current).toBe("the-key"));
  });
});

describe("useUserApiKeyState", () => {
  afterEach(() => {
    givenPlugin(null);
  });

  it("is neither loading nor failed without the Comet plugin", () => {
    const { result } = renderHook(() => useUserApiKeyState(), {
      wrapper: wrapperFor(new QueryClient()),
    });

    expect(result.current).toMatchObject({
      apiKey: "",
      isLoading: false,
      isError: false,
    });
  });

  it("is loading until the key arrives", async () => {
    givenPlugin(vi.fn().mockResolvedValue("the-key"));

    const { result } = renderHook(() => useUserApiKeyState(), {
      wrapper: wrapperFor(new QueryClient()),
    });

    expect(result.current.isLoading).toBe(true);
    await waitFor(() =>
      expect(result.current).toMatchObject({
        apiKey: "the-key",
        isLoading: false,
        isError: false,
      }),
    );
  });

  it("reports a failed load and loads the key on retry", async () => {
    givenPlugin(
      vi
        .fn()
        .mockRejectedValueOnce(new Error("unavailable"))
        .mockResolvedValueOnce("the-key"),
    );
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });

    const { result } = renderHook(() => useUserApiKeyState(), {
      wrapper: wrapperFor(queryClient),
    });
    await waitFor(() =>
      expect(result.current).toMatchObject({ apiKey: "", isError: true }),
    );

    act(() => result.current.retry());

    await waitFor(() =>
      expect(result.current).toMatchObject({
        apiKey: "the-key",
        isError: false,
      }),
    );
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
