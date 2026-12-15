import http from "node:http";
import type { AddressInfo } from "node:net";
import {
  CassetteStore,
  LIVE_KEY,
  PROVIDERS,
  REPLAY_KEY,
  cassetteKey,
  parseBody,
  type Provider,
} from "./cassettes";

// What the proxy does with a request depends on the key the test worker sent:
//   LIVE_KEY[:<test id>]: a test that needs the real provider (liveLlm.ts).
//               Forwarded with the real key (liveKey), never saved; the
//               provider's answer is kept per test id for liveLlm.
//   REPLAY_KEY, or no key: replay mode only. Answered from its recording;
//               without one it goes to the provider with the real key, not
//               saved (a fallback), and with no real key it fails the run.
//   the real key: a recording run. Answered as its mode says, and saved.
//   other:      a key the test chose itself. Forwarded as sent, never with
//               the real key swapped in, never answered from or saved to a
//               recording.
export type ProviderMode = "record" | "replay";

export type ProxyPlan = Partial<
  Record<
    Provider,
    {
      mode: ProviderMode;
      upstream?: string;
      liveKey?: string;
      // Record mode: answer from a recording when there is one, so only new
      // requests reach the provider and existing recordings stay as they are.
      onlyMissing?: boolean;
    }
  >
>;

// The provider's answer to one request of a live test. A live test that fails
// after the provider's last answer to it was a failure of the provider's own
// (providerFailed) is skipped (liveLlm.ts).
export interface LiveAnswer {
  at: number;
  test: string;
  providerFailed: boolean;
  description: string;
}

export interface LlmProxy {
  url: string;
  baseUrl: (provider: Provider) => string;
  // Replayed requests that had no recording: sent live, or without a key
  // missed.
  fallbacks: string[];
  misses: string[];
  live: LiveAnswer[];
  used: (provider: Provider) => Set<string>;
  // Recording run: requests whose answer this run could not save (rate limit,
  // provider error, refused write). With onlyMissing, a request answered from
  // an existing recording is not one of them.
  unrecorded: (provider: Provider) => string[];
  close: () => Promise<void>;
}

interface Reply {
  status: number;
  contentType: string;
  body: string;
}

// Answers that depend on the account or the moment, not on the request.
const ACCOUNT_OR_MOMENT = new Set([401, 403, 408, 409, 429]);

const isProviderFailure = (status: number, body: string) =>
  status >= 500 ||
  ACCOUNT_OR_MOMENT.has(status) ||
  // A retired or unavailable model.
  (status === 404 && /model/i.test(body)) ||
  // The provider could not fetch an image URL from a third-party host.
  (status === 400 && /while downloading|failed to download/i.test(body));

// A provider failure is never kept as the answer to replay.
const isRecordable = (reply: Reply) =>
  !isProviderFailure(reply.status, reply.body);

const HOP_BY_HOP = new Set([
  "host",
  "connection",
  "content-length",
  "accept-encoding",
  "transfer-encoding",
]);

const json = (status: number, value: unknown): Reply => ({
  status,
  contentType: "application/json",
  body: JSON.stringify(value),
});

export async function startLlmProxy(
  plan: ProxyPlan,
  store: CassetteStore = new CassetteStore(),
): Promise<LlmProxy> {
  const fallbacks: string[] = [];
  const misses: string[] = [];
  const live: LiveAnswer[] = [];
  const used = new Map<Provider, Set<string>>();
  const saved = new Set<string>();
  // A model does not answer the same request the same way twice, and replay
  // has one answer per request: a recording run asks once per request too.
  const asked = new Map<string, Promise<Reply>>();

  async function forward(
    provider: Provider,
    req: http.IncomingMessage,
    path: string,
    body: string,
    liveKey?: string,
    liveTest?: string,
  ): Promise<Reply> {
    const route = plan[provider]!;
    const { keyHeader, keyPrefix, upstream } = PROVIDERS[provider];
    const headers = new Headers();
    for (const [name, value] of Object.entries(req.headers)) {
      if (value !== undefined && !HOP_BY_HOP.has(name)) {
        headers.set(name, Array.isArray(value) ? value.join(", ") : value);
      }
    }
    if (liveKey) headers.set(keyHeader, `${keyPrefix}${liveKey}`);

    const method = req.method ?? "GET";
    try {
      const response = await fetch(`${route.upstream ?? upstream}${path}`, {
        method,
        headers,
        body: method === "GET" || method === "HEAD" ? undefined : body,
      });
      const text = await response.text();
      if (liveTest !== undefined) {
        live.push({
          at: Date.now(),
          test: liveTest,
          providerFailed: isProviderFailure(response.status, text),
          description: `${provider} answered ${response.status}: ${text.slice(0, 200)}`,
        });
      }
      return {
        status: response.status,
        contentType: response.headers.get("content-type") ?? "application/json",
        body: text,
      };
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      if (liveTest !== undefined) {
        live.push({
          at: Date.now(),
          test: liveTest,
          providerFailed: true,
          description: `${provider} unreachable: ${message}`,
        });
      }
      return json(502, { error: { message: `LLM proxy: ${message}` } });
    }
  }

  async function record(
    provider: Provider,
    req: http.IncomingMessage,
    path: string,
    body: string,
    key: string,
  ): Promise<Reply> {
    const reply = await forward(provider, req, path, body);
    if (isRecordable(reply)) {
      store.write(provider, key, {
        request: { method: req.method ?? "GET", path, body: parseBody(body) },
        response: {
          status: reply.status,
          contentType: reply.contentType,
          body: parseBody(reply.body),
        },
      });
      saved.add(`${provider} ${key}`);
    }
    return reply;
  }

  function recorded(provider: Provider, key: string): Reply | undefined {
    const cassette = store.read(provider, key);
    if (!cassette) return undefined;
    const { status, contentType, body } = cassette.response;
    return {
      status,
      contentType,
      body: typeof body === "string" ? body : JSON.stringify(body),
    };
  }

  async function answer(
    req: http.IncomingMessage,
    body: string,
  ): Promise<Reply> {
    const url = new URL(req.url ?? "/", "http://proxy");
    if (url.pathname === "/__llm/live") {
      const test = url.searchParams.get("test");
      return json(
        200,
        live.filter((answer) => answer.test === test),
      );
    }

    const [, name, ...rest] = url.pathname.split("/");
    const provider = name as Provider;
    const route = Object.hasOwn(plan, provider) ? plan[provider] : undefined;
    if (!route)
      return json(404, { error: { message: `No LLM proxy for ${req.url}` } });

    const method = req.method ?? "GET";
    const path = `/${rest.join("/")}${url.search}`;
    const { keyHeader, keyPrefix, apiKeyEnv } = PROVIDERS[provider];
    const sentKey = String(req.headers[keyHeader] ?? "").slice(
      keyPrefix.length,
    );

    if (sentKey === LIVE_KEY || sentKey.startsWith(`${LIVE_KEY}:`)) {
      if (!route.liveKey) {
        return json(401, {
          error: {
            message: `This test needs the real ${provider} API, and ${apiKeyEnv} is not set.`,
          },
        });
      }
      return forward(
        provider,
        req,
        path,
        body,
        route.liveKey,
        sentKey.slice(LIVE_KEY.length + 1),
      );
    }

    const ownKey =
      route.mode === "replay"
        ? sentKey !== REPLAY_KEY && sentKey !== ""
        : sentKey !== route.liveKey;
    if (ownKey) {
      return forward(provider, req, path, body);
    }

    const key = cassetteKey(method, path, body);
    if (!used.has(provider)) used.set(provider, new Set());
    used.get(provider)!.add(key);

    if (route.mode === "replay") {
      const reply = recorded(provider, key);
      if (reply) return reply;
      const request = `${provider} ${method} ${path} (${key}): ${body.slice(0, 200)}`;
      if (route.liveKey) {
        fallbacks.push(request);
        return forward(provider, req, path, body, route.liveKey);
      }
      misses.push(request);
      // 404 and not 5xx: the AI SDK retries server errors with a backoff.
      return json(404, {
        error: {
          message: `No recording for this ${provider} request (${method} ${path}, key ${key}), and ${apiKeyEnv} is not set to send it to the provider. Record it with ${apiKeyEnv} set and OPIK_TEST_LLM_RECORD=missing.`,
        },
      });
    }

    if (route.onlyMissing) {
      const reply = recorded(provider, key);
      if (reply) return reply;
    }

    const id = `${provider} ${key}`;
    let pending = asked.get(id);
    if (!pending) {
      pending = record(provider, req, path, body, key);
      asked.set(id, pending);
      // An answer that was not kept (rate limit, server error) is asked again.
      pending.then(
        (reply) => isRecordable(reply) || asked.delete(id),
        () => asked.delete(id),
      );
    }
    return pending;
  }

  const server = http.createServer((req, res) => {
    const chunks: Buffer[] = [];
    req.on("data", (chunk: Buffer) => chunks.push(chunk));
    req.on("end", () => {
      answer(req, Buffer.concat(chunks).toString("utf8"))
        .catch((error: unknown) =>
          json(500, {
            error: {
              message: `LLM proxy: ${error instanceof Error ? error.message : String(error)}`,
            },
          }),
        )
        .then((reply) => {
          res.writeHead(reply.status, { "content-type": reply.contentType });
          res.end(reply.body);
        });
    });
  });

  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  const url = `http://127.0.0.1:${port}`;

  return {
    url,
    baseUrl: (provider) => `${url}/${provider}`,
    fallbacks,
    misses,
    live,
    used: (provider) => used.get(provider) ?? new Set(),
    unrecorded: (provider) =>
      [...(used.get(provider) ?? [])].filter(
        (key) =>
          !saved.has(`${provider} ${key}`) &&
          !(plan[provider]?.onlyMissing && store.read(provider, key)),
      ),
    close: () =>
      new Promise((resolve, reject) =>
        server.close((error) => (error ? reject(error) : resolve())),
      ),
  };
}
