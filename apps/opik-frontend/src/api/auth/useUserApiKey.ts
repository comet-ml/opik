import { useCallback } from "react";
import {
  queryOptions,
  skipToken,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import { USER_API_KEY_KEY } from "@/api/api";
import usePluginsStore from "@/store/PluginsStore";

type GetUserApiKey = (signal?: AbortSignal) => Promise<string>;

// Re-read whenever it is used (mount, window focus, each action) and dropped
// from memory as soon as nothing shows it.
const userApiKeyQueryOptions = (getUserApiKey: GetUserApiKey | null) =>
  queryOptions({
    queryKey: [USER_API_KEY_KEY],
    queryFn: getUserApiKey ? ({ signal }) => getUserApiKey(signal) : skipToken,
    staleTime: 0,
    gcTime: 0,
  });

type UserApiKeyOptions = {
  enabled?: boolean;
};

export type UserApiKeyState = {
  apiKey: string;
  isLoading: boolean;
  isError: boolean;
  retry: () => void;
};

// Only the Comet plugin can answer; without it (OSS) there is no key, and the
// key is never loading or failed.
export function useUserApiKeyState({
  enabled = true,
}: UserApiKeyOptions = {}): UserApiKeyState {
  const getUserApiKey = usePluginsStore((state) => state.getUserApiKey);
  const { data, isLoading, isError, isRefetchError, refetch } = useQuery({
    ...userApiKeyQueryOptions(getUserApiKey),
    enabled,
  });
  const retry = useCallback(() => {
    void refetch();
  }, [refetch]);

  return {
    // The previous key stays shown while it reloads, but not once reloading fails.
    apiKey: isRefetchError ? "" : (data ?? ""),
    isLoading,
    isError,
    retry,
  };
}

export default function useUserApiKey(options?: UserApiKeyOptions): string {
  return useUserApiKeyState(options).apiKey;
}

// For code that needs the key at the moment of an action rather than on render.
export function useFetchUserApiKey(): () => Promise<string> {
  const queryClient = useQueryClient();
  const getUserApiKey = usePluginsStore((state) => state.getUserApiKey);

  return useCallback(async () => {
    if (!getUserApiKey) {
      return "";
    }

    return queryClient.fetchQuery(userApiKeyQueryOptions(getUserApiKey));
  }, [queryClient, getUserApiKey]);
}
