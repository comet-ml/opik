import { inject } from "vitest";
import { PROVIDERS, REPLAY_KEY, type Provider } from "./cassettes";

const llmProxy = inject("llmProxy");
if (llmProxy) process.env.OPIK_TEST_LLM_PROXY_URL = llmProxy.url;

for (const provider of Object.keys(PROVIDERS) as Provider[]) {
  const { apiKeyEnv, baseUrlEnv } = PROVIDERS[provider];
  const route = llmProxy?.providers[provider];
  const prefix = `OPIK_TEST_LLM_${provider.toUpperCase()}`;
  process.env[`${prefix}_MODE`] = route?.mode ?? "live";
  if (!route) continue;

  process.env[baseUrlEnv] = route.baseUrl;
  process.env[`${prefix}_LIVE`] = String(route.live);
  // A recording run keeps the real key: the recorder forwards it. Otherwise
  // it is replaced before any test runs, so only the proxy sends it.
  if (route.mode !== "record") process.env[apiKeyEnv] = REPLAY_KEY;
}
