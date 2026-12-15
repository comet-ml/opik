import type { TestProject } from "vitest/node";
import { CassetteStore, PROVIDERS, type Provider } from "./cassettes";
import { startLlmProxy, type ProviderMode, type ProxyPlan } from "./proxy";

export interface ProvidedProxy {
  url: string;
  providers: Partial<
    Record<Provider, { mode: ProviderMode; baseUrl: string; live: boolean }>
  >;
}

declare module "vitest" {
  export interface ProvidedContext {
    llmProxy: ProvidedProxy | null;
  }
}

// Decides, per provider, where the integration suite's LLM calls go.
//
// OPIK_TEST_LLM_MODE=replay (the default; pull requests): tests answer from
//   recordings, and a request with no recording fails the run, key or not.
//   Only the tests that need the real provider (liveLlm.ts) call it, with its
//   key; without the key they skip. A provider with neither key nor
//   recordings is not proxied: its tests skip on hasOpenAiApiKey() and
//   friends.
// OPIK_TEST_LLM_MODE=live (pushes to main, manual runs): no proxy; every call
//   goes to the provider, and the tests whose key is missing skip.
// OPIK_TEST_LLM_RECORD=missing (with a key): requests that have a recording
//   replay it; the others go to the provider through the proxy, which saves
//   the answer. OPIK_TEST_LLM_RECORD=all sends and saves every request.
export function planLlmCalls(
  env: NodeJS.ProcessEnv,
  hasRecordings: (provider: Provider) => boolean,
): { plan: ProxyPlan; summary: string } {
  const mode = env.OPIK_TEST_LLM_MODE || "replay";
  if (mode !== "replay" && mode !== "live") {
    throw new Error(`OPIK_TEST_LLM_MODE must be replay or live, not ${mode}`);
  }
  const record = env.OPIK_TEST_LLM_RECORD || undefined;
  if (record !== undefined && record !== "missing" && record !== "all") {
    throw new Error(
      `OPIK_TEST_LLM_RECORD must be missing or all, not ${record}`,
    );
  }
  const recording = record !== undefined;
  const plan: ProxyPlan = {};
  const summary: string[] = [];
  for (const provider of Object.keys(PROVIDERS) as Provider[]) {
    const { apiKeyEnv, baseUrlEnv } = PROVIDERS[provider];
    const liveKey = env[apiKeyEnv] || undefined;
    const upstream = env[baseUrlEnv];
    if (recording) {
      if (liveKey) {
        plan[provider] = {
          mode: "record",
          upstream,
          liveKey,
          onlyMissing: record === "missing",
        };
      }
    } else if (mode === "replay" && (liveKey || hasRecordings(provider))) {
      plan[provider] = { mode: "replay", upstream, liveKey };
    }
    const route = plan[provider];
    // A base URL from the environment (or .env) is where the real key goes.
    const via = upstream && route ? ` via ${new URL(upstream).host}` : "";
    summary.push(
      route
        ? `${provider} ${route.mode}${via}${route.liveKey ? " (live tests: on)" : ` (live tests skip: no ${apiKeyEnv})`}`
        : liveKey
          ? `${provider} live`
          : `${provider} off (no ${apiKeyEnv}${mode === "replay" && !recording ? " and no recordings" : ""}: its tests skip)`,
    );
  }
  if (recording && Object.keys(plan).length === 0) {
    throw new Error(
      `OPIK_TEST_LLM_RECORD=${record} needs OPENAI_API_KEY or ANTHROPIC_API_KEY`,
    );
  }
  const label = recording ? `record ${record}` : mode;
  return { plan, summary: `🧪 LLM calls (${label}): ${summary.join(", ")}` };
}

export default async function setup(project: TestProject) {
  const store = new CassetteStore(
    undefined,
    [
      ...Object.values(PROVIDERS).map(
        ({ apiKeyEnv }) => process.env[apiKeyEnv],
      ),
      process.env.OPENAI_ORG_ID,
    ].filter((secret): secret is string => !!secret),
  );
  const { plan, summary } = planLlmCalls(process.env, (provider) =>
    store.has(provider),
  );
  console.info(summary);

  const planned = Object.keys(plan) as Provider[];
  if (planned.length === 0) {
    project.provide("llmProxy", null);
    return;
  }

  const proxy = await startLlmProxy(plan, store);
  const provided: ProvidedProxy = { url: proxy.url, providers: {} };
  for (const provider of planned) {
    provided.providers[provider] = {
      mode: plan[provider]!.mode,
      baseUrl: proxy.baseUrl(provider),
      live: !!plan[provider]!.liveKey,
    };
  }
  project.provide("llmProxy", provided);

  return async () => {
    await proxy.close();
    const failed = proxy.live.filter((answer) => answer.providerFailed);
    if (failed.length > 0) {
      console.warn(
        `⚠️ ${failed.length} live LLM request(s) failed on the provider's side:\n  ${failed.map((answer) => answer.description).join("\n  ")}`,
      );
    }
    // A test can pass on a fallback path after an unanswered request, so the
    // run fails here whatever the tests reported.
    if (proxy.misses.length > 0) {
      throw new Error(
        `${proxy.misses.length} LLM request(s) had no recording. Record them with the provider key set and OPIK_TEST_LLM_RECORD=missing:\n  ${[...new Set(proxy.misses)].join("\n  ")}`,
      );
    }
    // Tests can pass on a fallback path here too; a run that leaves requests
    // without a recording must not be pruned or committed as complete.
    const unrecorded = planned.flatMap((provider) =>
      plan[provider]!.mode === "record"
        ? proxy.unrecorded(provider).map((key) => `${provider} ${key}`)
        : [],
    );
    if (unrecorded.length > 0) {
      throw new Error(
        `${unrecorded.length} LLM request(s) got no answer that could be saved (a provider error, a rate limit or a refused write; see the test output):\n  ${unrecorded.join("\n  ")}`,
      );
    }
    if (process.env.OPIK_TEST_LLM_PRUNE === "true") {
      // A partial or failed run asks for fewer recordings than the suite uses.
      const ran = project.vitest.state
        .getFiles()
        .filter((file) => file.projectName === project.name).length;
      const all = (await project.globTestFiles()).testFiles.length;
      const refusal =
        ran < all || project.config.testNamePattern
          ? "the run was filtered"
          : project.vitest.state.getCountOfFailedTests() > 0
            ? "tests failed"
            : undefined;
      if (refusal) {
        console.warn(`🧹 Not pruning recordings: ${refusal}`);
        return;
      }
      for (const provider of planned) {
        if (!store.has(provider)) continue;
        if (proxy.used(provider).size === 0) {
          console.warn(`🧹 Not pruning ${provider}: no test asked for it`);
          continue;
        }
        const removed = store.prune(provider, proxy.used(provider));
        console.info(`🧹 Removed ${removed} unused ${provider} recording(s)`);
      }
    }
  };
}
