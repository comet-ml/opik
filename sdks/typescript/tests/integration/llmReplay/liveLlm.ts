import { randomUUID } from "node:crypto";
import type { TestContext } from "vitest";
import { LIVE_KEY, PROVIDERS, type Provider } from "./cassettes";
import type { LiveAnswer } from "./proxy";

// Most LLM-backed tests check the SDK's own work around the call (model
// resolution, experiments, traces, score parsing) and replay recordings. A
// test whose subject only the real provider can answer, such as its token
// log-probabilities, wraps its body in liveLlm(provider, reason, ...).

const env = (provider: Provider, name: string) =>
  process.env[`OPIK_TEST_LLM_${provider.toUpperCase()}_${name}`];

// The proxy fronts this provider (replay or record) instead of the workers
// calling it directly.
const proxied = (provider: Provider) =>
  (env(provider, "MODE") ?? "live") !== "live";

const canCallLiveLlm = (provider: Provider) =>
  proxied(provider)
    ? env(provider, "LIVE") === "true"
    : !!process.env[PROVIDERS[provider].apiKeyEnv];

async function lastLiveAnswer(test: string): Promise<LiveAnswer | undefined> {
  const url = process.env.OPIK_TEST_LLM_PROXY_URL;
  if (!url) return undefined;
  // Never let this lookup hide the test's own error.
  try {
    const response = await fetch(`${url}/__llm/live?test=${test}`);
    return response.ok
      ? ((await response.json()) as LiveAnswer[]).at(-1)
      : undefined;
  } catch {
    return undefined;
  }
}

// Sends the test's calls to the real provider, and skips the test, with the
// reason, when its key is not set. A failure after the provider's last answer
// to this test was a failure of its own (rate limit, no credits, outage,
// retired model) also skips it on pull requests; a live run (main) has no
// proxy and fails on it, since the provider is what that run watches.
export function liveLlm<C extends TestContext>(
  provider: Provider,
  reason: string,
  test: (context: C) => Promise<void>,
): (context: C) => Promise<void> {
  return async (context) => {
    if (!canCallLiveLlm(provider)) {
      context.skip(
        `needs the real ${provider} API (${reason}) and ${PROVIDERS[provider].apiKeyEnv} is not set`,
      );
    }
    const name = PROVIDERS[provider].apiKeyEnv;
    const saved = process.env[name];
    const id = randomUUID();
    // Vitest does not stop a test body that timed out: restore the key once,
    // when the test ends, so a late body never leaves it live for later tests
    // or for the next attempt.
    let ended = !proxied(provider);
    const end = () => {
      if (ended) return;
      ended = true;
      if (saved === undefined) delete process.env[name];
      else process.env[name] = saved;
    };
    if (!ended) {
      process.env[name] = `${LIVE_KEY}:${id}`;
      context.onTestFinished(end);
    }
    try {
      await test(context);
    } catch (error) {
      const last = await lastLiveAnswer(id);
      if (last?.providerFailed) {
        // onTestFinished does not run for a skipped test.
        end();
        context.skip(
          `the ${provider} API failed this test's last request on its own side, not the SDK: ${last.description}`,
        );
      }
      throw error;
    }
  };
}
