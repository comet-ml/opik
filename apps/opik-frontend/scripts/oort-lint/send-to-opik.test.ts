import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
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
  totals: { "hex-color": 1, "arbitrary-value": 3 },
  outgoing: { total: 2, by_component: { Loader: 2 } },
  removed: { total: 0, by_component: {} },
  lookalike_files: { total: 5, pill_like: [], wrappers: [] },
  rule_off_comments: { total: 1, places: [] },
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
  it("logs the commit as input and the whole report as output", () => {
    const trace = buildTrace(report, {
      id: "trace-id",
      projectName: "oort-drift",
      now: new Date("2026-12-23T06:00:00Z"),
    });
    expect(trace).toMatchObject({
      id: "trace-id",
      project_name: "oort-drift",
      name: "oort-drift",
      start_time: "2026-12-23T06:00:00.000Z",
      end_time: "2026-12-23T06:00:00.000Z",
      input: { sha: "c44610e38f", date: "2026-12-23" },
      tags: ["oort-drift", "oort-lint-v1"],
    });
    expect(trace.output).toBe(report);
  });
});

describe("buildScores", () => {
  it("adds one feedback score per number, so each one charts over time", () => {
    const scores = buildScores(report, {
      id: "trace-id",
      projectName: "oort-drift",
    });
    expect(Object.fromEntries(scores.map((s) => [s.name, s.value]))).toEqual({
      total: 4,
      per_1k_lines: 4,
      "hex-color": 1,
      "arbitrary-value": 3,
      outgoing_imports: 2,
      removed_imports: 0,
      lookalike_files: 5,
      rule_off_comments: 1,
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

describe("main", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("skips without sending when the key is set but the workspace is not", async () => {
    const dir = mkdtempSync(path.join(os.tmpdir(), "oort-send-"));
    const file = path.join(dir, "report.json");
    writeFileSync(file, JSON.stringify(report));
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    const log = vi.spyOn(console, "log").mockImplementation(() => {});

    try {
      expect(await main([file], { OPIK_API_KEY: "key" })).toBe(0);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }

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
