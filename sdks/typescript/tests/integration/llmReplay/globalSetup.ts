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
// Tests answer from recordings. The tests that need the real provider
//   (liveLlm.ts) call it with its key; without the key they skip. A provider
//   with neither key nor recordings is not proxied: its tests skip on
//   hasOpenAiApiKey() and friends.
// OPIK_TEST_LLM_RECORD says what happens to a request with no recording:
//   none: it fails the run. The default in CI, so CI never calls a provider
//         for a request that is not a live test's.
//   missing: with the provider's key, it goes to the provider and the answer
//         is saved, to be committed with the change. The default outside CI;
//         without the key it fails the run.
//   all: with the key, every request goes to the provider and is saved again.
export function planLlmCalls(
  env: NodeJS.ProcessEnv,
  hasRecordings: (provider: Provider) => boolean,
): { plan: ProxyPlan; summary: string } {
  // Anything set in CI, even "false", keeps CI from recording.
  const inCi = !!env.CI || !!env.GITHUB_ACTIONS;
  const record = env.OPIK_TEST_LLM_RECORD || (inCi ? "none" : "missing");
  if (record !== "none" && record !== "missing" && record !== "all") {
    throw new Error(
      `OPIK_TEST_LLM_RECORD must be none, missing or all, not ${record}`,
    );
  }
  const plan: ProxyPlan = {};
  const summary: string[] = [];
  for (const provider of Object.keys(PROVIDERS) as Provider[]) {
    const { apiKeyEnv, baseUrlEnv } = PROVIDERS[provider];
    const liveKey = env[apiKeyEnv] || undefined;
    const upstream = env[baseUrlEnv];
    if (record !== "none" && liveKey) {
      plan[provider] = {
        mode: "record",
        upstream,
        liveKey,
        onlyMissing: record === "missing",
      };
    } else if (liveKey || hasRecordings(provider)) {
      plan[provider] = { mode: "replay", upstream, liveKey };
    }
    const route = plan[provider];
    // A base URL from the environment (or .env) is where the real key goes.
    const via = upstream && route ? ` via ${new URL(upstream).host}` : "";
    summary.push(
      !route
        ? `${provider} off (no ${apiKeyEnv} and no recordings: its tests skip)`
        : route.mode === "record"
          ? `${provider} record ${record}${via}`
          : `${provider} replay${via}${route.liveKey ? " (live tests: on)" : ` (no ${apiKeyEnv}: live tests skip)`}`,
    );
  }
  if (
    env.OPIK_TEST_LLM_RECORD &&
    record !== "none" &&
    !Object.values(plan).some((route) => route.mode === "record")
  ) {
    throw new Error(
      `OPIK_TEST_LLM_RECORD=${record} needs OPENAI_API_KEY or ANTHROPIC_API_KEY`,
    );
  }
  return { plan, summary: `🧪 LLM calls: ${summary.join(", ")}` };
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
        `${proxy.misses.length} LLM request(s) had no recording. Record them: run the suite outside CI with the provider key set, and commit the new files:\n  ${[...new Set(proxy.misses)].join("\n  ")}`,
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
    // A partial or failed run asks for fewer recordings than the suite uses.
    const files = project.vitest.state
      .getFiles()
      .filter((file) => file.projectName === project.name);
    const all = (await project.globTestFiles()).testFiles.length;
    const incomplete =
      files.length < all || project.config.testNamePattern
        ? "the run was filtered"
        : files.some((file) => file.result?.state === "fail") ||
            project.vitest.state.getCountOfFailedTests() > 0
          ? "tests failed"
          : undefined;
    const withRecordings = planned.filter((provider) => store.has(provider));
    if (process.env.OPIK_TEST_LLM_PRUNE === "true") {
      if (incomplete) {
        console.warn(`🧹 Not pruning recordings: ${incomplete}`);
        return;
      }
      for (const provider of withRecordings) {
        if (proxy.used(provider).size === 0) {
          console.warn(`🧹 Not pruning ${provider}: no test asked for it`);
          continue;
        }
        const removed = store.prune(provider, proxy.used(provider));
        console.info(`🧹 Removed ${removed} unused ${provider} recording(s)`);
      }
      return;
    }
    if (incomplete) return;
    const unused = withRecordings.flatMap((provider) =>
      store
        .unused(provider, proxy.used(provider))
        .map((key) => `${provider}/${key}.json`),
    );
    if (unused.length > 0) {
      throw new Error(
        `${unused.length} LLM recording(s) were not used by any test. Delete them, or run the whole suite with OPIK_TEST_LLM_PRUNE=true:\n  ${unused.join("\n  ")}`,
      );
    }
  };
}
