import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CHECKS, toProductSummary } from "./oort-report.mjs";
import {
  buildScores,
  buildTrace,
  main,
  send,
  settings,
} from "./send-to-opik.mjs";

const report = {
  sha: "c44610e38f",
  date: "2026-12-23",
  method: "oort-lint-v1",
  files_checked: 2,
  lines_checked: 1000,
  total: 4,
  per_1k_lines: 4,
  totals: {
    ...Object.fromEntries(CHECKS.map(({ check }) => [check, 0])),
    "hex-color": 1,
    "arbitrary-value": 3,
  },
  top_areas_by_rate: [],
  outgoing: { total: 2, by_component: { Loader: 2 } },
  removed: { total: 0, by_component: {} },
  lookalike_files: { total: 5, pill_like: [], wrappers: [] },
  kept_on_purpose: { total: 1, places: [] },
};

describe("settings", () => {
  it("falls back to Opik cloud and the oort-drift project when values are empty", () => {
    expect(
      settings({
        OPIK_API_KEY: "",
        OPIK_URL_OVERRIDE: "",
        OPIK_PROJECT_NAME: "",
      }),
    ).toEqual({
      apiKey: null,
      workspace: null,
      url: "https://www.comet.com/opik/api",
      projectName: "oort-drift",
    });
  });

  it("drops a trailing slash from the URL", () => {
    expect(
      settings({ OPIK_URL_OVERRIDE: "http://localhost:5173/api/" }).url,
    ).toBe("http://localhost:5173/api");
  });
});

describe("buildTrace", () => {
  it("shows a readable summary and keeps the whole report as metadata", () => {
    const trace = buildTrace(report, {
      id: "trace-id",
      projectName: "oort-drift",
      now: new Date("2026-12-23T06:00:00Z"),
    });
    expect(trace).toMatchObject({
      id: "trace-id",
      project_name: "oort-drift",
      name: "Design drift check",
      start_time: "2026-12-23T06:00:00.000Z",
      end_time: "2026-12-23T06:00:00.000Z",
      input: {
        question: "How well did Opik follow its design system on 23 Dec 2026?",
      },
      output: { answer: toProductSummary(report) },
      tags: ["oort-drift", "oort-lint-v1"],
    });
    expect(trace.metadata).toBe(report);
  });
});

describe("buildScores", () => {
  it("adds one feedback score per number, so each one charts over time", () => {
    const scores = buildScores(report, {
      id: "trace-id",
      projectName: "oort-drift",
    });
    expect(Object.fromEntries(scores.map((s) => [s.name, s.value]))).toEqual({
      "Design mismatches": 4,
      "Mismatch rate": 4,
      "One-off sizes": 3,
      "Low-contrast text": 0,
      "Hand-built controls": 0,
      "Vague error titles": 0,
      "Old loaders/panels": 0,
      "Hand-typed colors": 1,
      "Wrong words": 0,
    });
    expect(
      scores.every(
        (s) =>
          s.id === "trace-id" &&
          s.project_name === "oort-drift" &&
          s.source === "sdk",
      ),
    ).toBe(true);
  });
});

describe("score reasons", () => {
  it("explains every score, each in its own words", () => {
    const reasons = buildScores(report, {
      id: "trace-id",
      projectName: "oort-drift",
    }).map((s) => s.reason);
    expect(
      reasons.every((reason) => reason.endsWith(". Lower is better.")),
    ).toBe(true);
    expect(new Set(reasons).size).toBe(reasons.length);
  });
});

describe("main", () => {
  let dir: string;
  let file: string;

  beforeEach(() => {
    dir = mkdtempSync(path.join(os.tmpdir(), "oort-send-"));
    file = path.join(dir, "report.json");
    writeFileSync(file, JSON.stringify(report));
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    rmSync(dir, { recursive: true, force: true });
  });

  it("sends the trace first, then its scores, to the given workspace", async () => {
    const fetch = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetch);
    vi.spyOn(console, "log").mockImplementation(() => {});

    const code = await main([file], {
      OPIK_API_KEY: "key",
      OPIK_WORKSPACE: "ws",
      OPIK_URL_OVERRIDE: "https://opik.test/api",
      OPIK_PROJECT_NAME: "drift",
    });

    expect(code).toBe(0);
    const calls = fetch.mock.calls as unknown as [
      string,
      { method: string; body: string; headers: Record<string, string> },
    ][];
    expect(calls.map(([url, { method }]) => `${method} ${url}`)).toEqual([
      "POST https://opik.test/api/v1/private/traces",
      "PUT https://opik.test/api/v1/private/traces/feedback-scores",
    ]);
    for (const [, { headers }] of calls)
      expect(headers).toMatchObject({
        authorization: "key",
        "Comet-Workspace": "ws",
      });
    const trace = JSON.parse(calls[0][1].body);
    const { scores } = JSON.parse(calls[1][1].body);
    expect(trace.project_name).toBe("drift");
    expect(scores).toEqual(
      buildScores(report, { id: trace.id, projectName: "drift" }),
    );
  });

  it("fails when Opik refuses the report", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response("bad key", { status: 401 })),
    );

    await expect(
      main([file], { OPIK_API_KEY: "key", OPIK_WORKSPACE: "ws" }),
    ).rejects.toThrow("failed with 401: bad key");
  });

  it("skips without sending when the key is set but the workspace is not", async () => {
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    const log = vi.spyOn(console, "log").mockImplementation(() => {});

    expect(await main([file], { OPIK_API_KEY: "key" })).toBe(0);

    expect(fetch).not.toHaveBeenCalled();
    expect(log.mock.calls.join("\n")).toContain("OPIK_WORKSPACE is not set");
  });
});

describe("send", () => {
  const config = {
    apiKey: "key",
    workspace: "ws",
    url: "https://opik.test/api",
  };
  const request = { method: "PUT", body: "{}" };

  afterEach(() => vi.unstubAllGlobals());

  it("retries once after a server error or a network error", async () => {
    const fetch = vi
      .fn()
      .mockResolvedValueOnce(new Response("busy", { status: 503 }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
      .mockRejectedValueOnce(new TypeError("fetch failed"))
      .mockResolvedValueOnce(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetch);

    await send(config, "/v1/private/traces", request, 0);
    await send(config, "/v1/private/traces", request, 0);

    expect(fetch).toHaveBeenCalledTimes(4);
  });

  it("takes a 409 as saved only when a retry creates the trace again", async () => {
    const answers = (...statuses: number[]) => {
      const fetch = vi.fn();
      for (const status of statuses)
        fetch.mockResolvedValueOnce(new Response("conflict", { status }));
      vi.stubGlobal("fetch", fetch);
    };
    const create = { method: "POST", body: "{}" };

    answers(503, 409);
    await expect(send(config, "/r", create, 0)).resolves.toBeUndefined();
    answers(409);
    await expect(send(config, "/r", create, 0)).rejects.toThrow("409");
    answers(503, 409);
    await expect(send(config, "/r", request, 0)).rejects.toThrow("409");
  });

  it("fails after the retry, and never retries a client error", async () => {
    const fetch = vi
      .fn()
      .mockResolvedValueOnce(new Response("busy", { status: 502 }))
      .mockResolvedValueOnce(new Response("still busy", { status: 502 }))
      .mockResolvedValueOnce(new Response("bad key", { status: 401 }));
    vi.stubGlobal("fetch", fetch);

    await expect(send(config, "/r", request, 0)).rejects.toThrow(
      "PUT /r failed with 502: still busy",
    );
    await expect(send(config, "/r", request, 0)).rejects.toThrow(
      "PUT /r failed with 401: bad key",
    );
    expect(fetch).toHaveBeenCalledTimes(3);
  });
});
