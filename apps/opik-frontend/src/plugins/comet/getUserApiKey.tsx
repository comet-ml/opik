import axios from "axios";
import api from "./api";
import { User } from "./types";

// Fallback for Comet deployments that don't serve /auth/api-key yet.
const getApiKeyFromAuthTest = async (signal?: AbortSignal) => {
  const { data } = await api.get<User>("/auth/test", { signal });
  return data.apiKeys?.[0] ?? "";
};

const getUserApiKey = async (signal?: AbortSignal): Promise<string> => {
  try {
    const { data } = await api.get<{ apiKey: string }>("/auth/api-key", {
      signal,
    });
    return data.apiKey ?? "";
  } catch (error) {
    if (axios.isCancel(error) || signal?.aborted) {
      throw error;
    }
    return getApiKeyFromAuthTest(signal);
  }
};

export default getUserApiKey;
