import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  CassetteStore,
  LIVE_KEY,
  REPLAY_KEY,
} from "../../integration/llmReplay/cassettes";
import {
  startLlmProxy,
  type LlmProxy,
} from "../../integration/llmReplay/proxy";

const SECRET = "sk-test-credential-123456";

describe("LLM record/replay proxy", () => {
  let dir: string;
  let upstream: http.Server;
  let upstreamUrl: string;
  let upstreamCalls: { authorization?: string; body: string }[];
  let upstreamReply: { status: number; body: unknown };
  const proxies: LlmProxy[] = [];
  // Workers send the real key when recording and a placeholder when replaying.
  const workerKey = new Map<LlmProxy, string>();

  const start = async (
    mode: "record" | "replay",
    liveKey?: string,
    onlyMissing?: boolean,
  ) => {
    const proxy = await startLlmProxy(
      {
        openai: {
          mode,
          upstream: upstreamUrl,
          // A recording run always has the real key: the workers send it.
          liveKey: liveKey ?? (mode === "record" ? SECRET : undefined),
          onlyMissing,
        },
      },
      new CassetteStore(dir, [SECRET]),
    );
    proxies.push(proxy);
    workerKey.set(proxy, mode === "replay" ? REPLAY_KEY : SECRET);
    return proxy;
  };

  const post = (
    proxy: LlmProxy,
    body: unknown,
    key = workerKey.get(proxy)!,
    headers: Record<string, string> = {},
  ) =>
    fetch(`${proxy.baseUrl("openai")}/responses`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        authorization: `Bearer ${key}`,
        ...headers,
      },
      body: JSON.stringify(body),
    });

  const liveAnswers = async (proxy: LlmProxy, test: string) =>
    (await fetch(`${proxy.url}/__llm/live?test=${test}`)).json();

  const recordings = () =>
    fs.existsSync(path.join(dir, "openai"))
      ? fs.readdirSync(path.join(dir, "openai"))
      : [];

  beforeEach(async () => {
    dir = fs.mkdtempSync(path.join(os.tmpdir(), "llm-replay-"));
    upstreamCalls = [];
    upstreamReply = { status: 200, body: { answer: "from the model" } };
    upstream = http.createServer((req, res) => {
      let body = "";
      req.on("data", (chunk) => (body += chunk));
      req.on("end", () => {
        upstreamCalls.push({ authorization: req.headers.authorization, body });
        res.writeHead(upstreamReply.status, {
          "content-type": "application/json",
          "openai-organization": "org-private",
        });
        res.end(JSON.stringify(upstreamReply.body));
      });
    });
    await new Promise<void>((resolve) =>
      upstream.listen(0, "127.0.0.1", resolve),
    );
    upstreamUrl = `http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`;
  });

  afterEach(async () => {
    await Promise.all(proxies.splice(0).map((proxy) => proxy.close()));
    await new Promise((resolve) => upstream.close(resolve));
    fs.rmSync(dir, { recursive: true, force: true });
  });

  it("replays what it recorded without calling the provider again", async () => {
    const recorded = await post(await start("record"), {
      model: "m",
      input: "hi",
    });
    expect(recorded.status).toBe(200);
    expect(await recorded.json()).toEqual({ answer: "from the model" });
    expect(upstreamCalls).toHaveLength(1);
    expect(upstreamCalls[0].authorization).toBe(`Bearer ${SECRET}`);

    const replaying = await start("replay");
    const replayed = await post(replaying, { input: "hi", model: "m" });
    expect(replayed.status).toBe(200);
    expect(await replayed.json()).toEqual({ answer: "from the model" });
    expect(upstreamCalls).toHaveLength(1);
    expect(replaying.misses).toEqual([]);
  });

  it("records only new requests and keeps existing recordings when asked to", async () => {
    await post(await start("record"), { model: "m", input: "hi" });
    const before = fs.readFileSync(path.join(dir, "openai", recordings()[0]));
    upstreamReply = { status: 200, body: { answer: "a new answer" } };

    const proxy = await start("record", undefined, true);
    const kept = await post(proxy, { model: "m", input: "hi" });
    const added = await post(proxy, { model: "m", input: "bye" });

    expect(await kept.json()).toEqual({ answer: "from the model" });
    expect(await added.json()).toEqual({ answer: "a new answer" });
    expect(upstreamCalls).toHaveLength(2);
    expect(recordings()).toHaveLength(2);
    expect(
      fs
        .readFileSync(path.join(dir, "openai", recordings()[0]))
        .equals(before) ||
        fs
          .readFileSync(path.join(dir, "openai", recordings()[1]))
          .equals(before),
    ).toBe(true);
    expect(proxy.used("openai").size).toBe(2);
  });

  it("lists the requests of a recording run whose answer could not be saved", async () => {
    upstreamReply = { status: 429, body: { error: { message: "slow down" } } };
    const proxy = await start("record");

    await post(proxy, { model: "m", input: "hi" });
    expect(proxy.unrecorded("openai")).toHaveLength(1);

    upstreamReply = { status: 200, body: { answer: "from the model" } };
    await post(proxy, { model: "m", input: "hi" });
    expect(proxy.unrecorded("openai")).toEqual([]);
  });

  it("lists a request whose new answer was not saved even when an old recording exists", async () => {
    await post(await start("record"), { model: "m", input: "hi" });
    upstreamReply = { status: 500, body: { error: { message: "down" } } };

    const all = await start("record");
    await post(all, { model: "m", input: "hi" });
    const missing = await start("record", undefined, true);
    await post(missing, { model: "m", input: "hi" });

    expect(all.unrecorded("openai")).toHaveLength(1);
    expect(missing.unrecorded("openai")).toEqual([]);
  });

  it("asks the provider once for identical requests in one recording run", async () => {
    const proxy = await start("record");
    let answers = 0;
    upstream.removeAllListeners("request");
    upstream.on("request", (req, res) => {
      req.resume();
      req.on("end", () => {
        res.writeHead(200, { "content-type": "application/json" });
        res.end(JSON.stringify({ answer: ++answers }));
      });
    });

    const [first, second] = await Promise.all([
      post(proxy, { model: "m", input: "hi" }),
      post(proxy, { model: "m", input: "hi" }),
    ]);
    const third = await post(proxy, { model: "m", input: "hi" });
    const other = await post(proxy, { model: "m", input: "bye" });

    expect(await first.json()).toEqual({ answer: 1 });
    expect(await second.json()).toEqual({ answer: 1 });
    expect(await third.json()).toEqual({ answer: 1 });
    expect(await other.json()).toEqual({ answer: 2 });
  });

  it("prunes the recordings a run did not use", async () => {
    const recording = await start("record");
    await post(recording, { model: "m", input: "kept" });
    await post(recording, { model: "m", input: "stale" });
    expect(recordings()).toHaveLength(2);

    const replaying = await start("replay");
    await post(replaying, { model: "m", input: "kept" });
    const removed = new CassetteStore(dir).prune(
      "openai",
      replaying.used("openai"),
    );

    expect(removed).toBe(1);
    expect(recordings()).toHaveLength(1);
    expect((await post(replaying, { model: "m", input: "kept" })).status).toBe(
      200,
    );
  });

  it("asks again after an answer that was not kept", async () => {
    const proxy = await start("record");
    upstreamReply = { status: 429, body: { error: { message: "slow down" } } };
    expect((await post(proxy, { model: "m" })).status).toBe(429);

    upstreamReply = { status: 200, body: { answer: "from the model" } };
    expect((await post(proxy, { model: "m" })).status).toBe(200);
    expect(upstreamCalls).toHaveLength(2);
  });

  it("stores the request and the answer, and nothing from the headers", async () => {
    await post(
      await start("record", SECRET),
      { model: "m", input: "x".repeat(20_000) },
      SECRET,
      {
        "openai-organization": "org-sent-by-sdk",
        "x-api-key": "another-header-credential",
        cookie: "session=cookie-value",
      },
    );

    const [file] = recordings();
    const text = fs.readFileSync(path.join(dir, "openai", file), "utf8");
    for (const value of [
      SECRET,
      "Bearer",
      "authorization",
      "org-sent-by-sdk",
      "another-header-credential",
      "cookie-value",
      "org-private",
    ]) {
      expect(text).not.toContain(value);
    }
    expect(text).not.toContain("x".repeat(11_000));
    expect(JSON.parse(text)).toMatchObject({
      request: { method: "POST", path: "/responses", body: { model: "m" } },
      response: { status: 200, body: { answer: "from the model" } },
    });

    const replayed = await post(await start("replay"), {
      model: "m",
      input: "x".repeat(20_000),
    });
    expect(replayed.status).toBe(200);
  });

  it("fails a request that has no recording, without retrying it", async () => {
    await post(await start("record"), { model: "m", input: "hi" });

    const proxy = await start("replay");
    const response = await post(proxy, { model: "m", input: "something else" });

    expect(response.status).toBe(404);
    expect((await response.json()).error.message).toMatch(
      /No recording for this openai request.*OPIK_TEST_LLM_RECORD=missing/,
    );
    expect(proxy.misses).toHaveLength(1);
    expect(proxy.fallbacks).toEqual([]);
    expect(upstreamCalls).toHaveLength(1);
  });

  it.each([
    [401, { error: { message: "not now" } }],
    [429, { error: { message: "not now" } }],
    [500, { error: { message: "not now" } }],
    [404, { error: { message: "The model gpt-x does not exist" } }],
    [400, { error: { message: "Error while downloading https://x/cat" } }],
  ])(
    "passes a %i that the provider caused through without recording it",
    async (status, body) => {
      upstreamReply = { status, body };

      const response = await post(await start("record"), { model: "m" });

      expect(response.status).toBe(status);
      expect(recordings()).toEqual([]);
    },
  );

  it("records a request the provider rejects as invalid", async () => {
    upstreamReply = { status: 400, body: { error: { message: "bad schema" } } };
    await post(await start("record"), { model: "m" });

    const replayed = await post(await start("replay"), { model: "m" });

    expect(replayed.status).toBe(400);
    expect(await replayed.json()).toEqual({ error: { message: "bad schema" } });
  });

  it("refuses to record an answer that contains a credential", async () => {
    upstreamReply = { status: 200, body: { echo: SECRET } };

    const response = await post(await start("record"), { model: "m" });

    expect(response.status).toBe(500);
    expect(recordings()).toEqual([]);
  });

  it("refuses to record a request that contains a credential", async () => {
    const response = await post(await start("record"), {
      model: "m",
      input: `my key is ${SECRET}`,
    });

    expect(response.status).toBe(500);
    expect(recordings()).toEqual([]);
  });

  describe("with the provider key", () => {
    it("sends a request marked live to the provider with the real key, and keeps nothing", async () => {
      await post(await start("record"), { model: "m", input: "hi" });
      const proxy = await start("replay", SECRET);

      const response = await post(proxy, { model: "m", input: "hi" }, LIVE_KEY);

      expect(response.status).toBe(200);
      expect(upstreamCalls).toHaveLength(2);
      expect(upstreamCalls[1].authorization).toBe(`Bearer ${SECRET}`);
      expect(proxy.used("openai").size).toBe(0);
      expect(recordings()).toHaveLength(1);
    });

    it("sends a request marked live to the provider when recording, without saving it", async () => {
      const proxy = await start("record", SECRET);

      await post(proxy, { model: "m", input: "live" }, LIVE_KEY);

      expect(upstreamCalls).toHaveLength(1);
      expect(upstreamCalls[0].authorization).toBe(`Bearer ${SECRET}`);
      expect(recordings()).toEqual([]);
    });

    it("sends a replayed request that has no recording to the provider, and saves nothing", async () => {
      const proxy = await start("replay", SECRET);

      const response = await post(proxy, { model: "m" }, REPLAY_KEY);

      expect(response.status).toBe(200);
      expect(await response.json()).toEqual({ answer: "from the model" });
      expect(upstreamCalls).toHaveLength(1);
      expect(upstreamCalls[0].authorization).toBe(`Bearer ${SECRET}`);
      expect(proxy.fallbacks).toHaveLength(1);
      expect(proxy.misses).toEqual([]);
      expect(recordings()).toEqual([]);
    });

    it("treats a replayed request with no key as a placeholder, sending it with the real key", async () => {
      const proxy = await start("replay", SECRET);

      const response = await post(proxy, { model: "m" }, "");

      expect(response.status).toBe(200);
      expect(upstreamCalls[0].authorization).toBe(`Bearer ${SECRET}`);
      expect(proxy.fallbacks).toHaveLength(1);
    });

    it("still replays a request that has a recording", async () => {
      await post(await start("record"), { model: "m" });
      const proxy = await start("replay", SECRET);

      expect((await post(proxy, { model: "m" }, REPLAY_KEY)).status).toBe(200);

      expect(upstreamCalls).toHaveLength(1);
      expect(proxy.misses).toEqual([]);
      expect(proxy.fallbacks).toEqual([]);
    });

    it("never answers a recording run's own-key request from a recording", async () => {
      await post(await start("record"), { model: "m" });
      upstreamReply = { status: 401, body: { error: { message: "bad key" } } };
      const proxy = await start("record", undefined, true);

      const response = await post(proxy, { model: "m" }, "sk-wrong-key");

      expect(response.status).toBe(401);
      expect(upstreamCalls).toHaveLength(2);
      expect(proxy.used("openai").size).toBe(0);
    });

    it.each(["replay", "record"] as const)(
      "forwards a key the test chose itself as sent, never the real one (%s)",
      async (mode) => {
        upstreamReply = {
          status: 401,
          body: { error: { message: "bad key" } },
        };
        const proxy = await start(mode, SECRET);

        const response = await post(proxy, { model: "m" }, "sk-wrong-key");

        expect(response.status).toBe(401);
        expect(upstreamCalls).toHaveLength(1);
        expect(upstreamCalls[0].authorization).toBe("Bearer sk-wrong-key");
        expect(recordings()).toEqual([]);
        expect(proxy.misses).toEqual([]);
      },
    );
  });

  it("refuses a request marked live when the provider key is not set", async () => {
    const proxy = await start("replay");

    const response = await post(proxy, { model: "m" }, LIVE_KEY);

    expect(response.status).toBe(401);
    expect((await response.json()).error.message).toMatch(/OPENAI_API_KEY/);
    expect(upstreamCalls).toEqual([]);
  });

  it.each([
    [429, { error: { message: "You exceeded your current quota" } }],
    [503, { error: { message: "overloaded" } }],
    [
      404,
      {
        error: { code: "model_not_found", message: "The model does not exist" },
      },
    ],
    [
      400,
      { error: { message: "Error while downloading https://example.com/cat" } },
    ],
  ])(
    "reports a %i to a live test as the provider's own failure, to that test only",
    async (status, body) => {
      upstreamReply = { status, body };
      const proxy = await start("replay", SECRET);

      await post(proxy, { model: "m" }, `${LIVE_KEY}:test-a`);

      const [answer] = await liveAnswers(proxy, "test-a");
      expect(answer.providerFailed).toBe(true);
      expect(answer.description).toContain(`openai answered ${status}`);
      expect(await liveAnswers(proxy, "test-b")).toEqual([]);
      expect(upstreamCalls[0].authorization).toBe(`Bearer ${SECRET}`);
    },
  );

  it("reports a request the provider rejects as invalid as the test's own failure", async () => {
    upstreamReply = { status: 400, body: { error: { message: "bad schema" } } };
    const proxy = await start("replay", SECRET);

    await post(proxy, { model: "m" }, `${LIVE_KEY}:test-a`);

    expect((await liveAnswers(proxy, "test-a"))[0].providerFailed).toBe(false);
  });

  it("keeps no answers for requests that are not live", async () => {
    upstreamReply = { status: 429, body: { error: { message: "slow down" } } };
    const proxy = await start("record", SECRET);

    await post(proxy, { model: "m" });

    expect(proxy.live).toEqual([]);
  });

  it("reports an unreachable provider", async () => {
    await new Promise((resolve) => upstream.close(resolve));
    upstream = http.createServer();
    await new Promise<void>((resolve) =>
      upstream.listen(0, "127.0.0.1", resolve),
    );
    const proxy = await startLlmProxy(
      {
        openai: {
          mode: "replay",
          upstream: "http://127.0.0.1:9/v1",
          liveKey: SECRET,
        },
      },
      new CassetteStore(dir, [SECRET]),
    );
    proxies.push(proxy);

    const response = await post(proxy, { model: "m" }, `${LIVE_KEY}:test-a`);

    expect(response.status).toBe(502);
    const [answer] = await liveAnswers(proxy, "test-a");
    expect(answer.providerFailed).toBe(true);
    expect(answer.description).toMatch(/unreachable/);
  });
});
