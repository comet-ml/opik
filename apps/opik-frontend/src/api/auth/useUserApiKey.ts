import { useCallback } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { USER_API_KEY_KEY } from "@/api/api";
import usePluginsStore from "@/store/PluginsStore";

const QUERY_KEY = [USER_API_KEY_KEY];

// Fetched when a component needs the key, never on page load.
// Only the Comet plugin can answer; without it (OSS) there is no key and this stays "".
export default function useUserApiKey(): string {
  const getUserApiKey = usePluginsStore((state) => state.getUserApiKey);

  const { data } = useQuery({
    queryKey: QUERY_KEY,
    queryFn: ({ signal }) => getUserApiKey!(signal),
    enabled: Boolean(getUserApiKey),
    staleTime: Infinity,
  });

  return data ?? "";
}

// For code that needs the key at the moment of an action rather than on render.
export function useFetchUserApiKey(): () => Promise<string> {
  const queryClient = useQueryClient();
  const getUserApiKey = usePluginsStore((state) => state.getUserApiKey);

  return useCallback(async () => {
    if (!getUserApiKey) {
      return "";
    }

    return queryClient.fetchQuery({
      queryKey: QUERY_KEY,
      queryFn: ({ signal }) => getUserApiKey(signal),
      staleTime: Infinity,
    });
  }, [queryClient, getUserApiKey]);
}
