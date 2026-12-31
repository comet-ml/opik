import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildReport, toProductSummary } from "./oort-report.mjs";
import {
  buildScores,
  buildTrace,
  main,
  send,
  settings,
} from "./send-to-opik.mjs";

const found = (
  file: string,
  check: string,
  code: { message?: string; source?: string } = {},
) => ({
  file,
  line: 1,
  column: 1,
  check,
  message: "",
  source: "",
  ...code,
});

const dashboard = (id: string, title: string, heading: string) => ({
  id,
  config: {
    sections: [
      { widgets: [{ title, config: { content: `| ${heading} |\n| --- |` } }] },
    ],
  },
});

const report = buildReport({
  sha: "c44610e38f",
  date: "2026-12-23",
  problems: [
    found("src/lib/colors.ts", "hex-color"),
    found("src/v2/pages/TopicsPage/A.tsx", "arbitrary-value", {
      message: "value w-[1px].",
    }),
    found("src/v2/pages/TopicsPage/A.tsx", "arbitrary-value", {
      message: "value h-[1px].",
    }),
    found("src/v2/pages/LogsPage/B.tsx", "arbitrary-value", {
      message: "value w-[2px].",
    }),
  ],
  lineCounts: { "src/v2/pages/TopicsPage/A.tsx": 1000 },
});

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
      "Low-contrast texts": 0,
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
  const reasonsOf = (problems: ReturnType<typeof found>[]) =>
    Object.fromEntries(
      buildScores(
        buildReport({
          sha: "c44610e38f",
          date: "2026-12-23",
          problems,
          lineCounts: { "src/v2/pages/TopicsPage/A.tsx": 1000 },
        }),
        { id: "trace-id", projectName: "oort-drift" },
      ).map((s) => [s.name, s.reason]),
    );

  it("say what a number is made of and where most of it is", () => {
    const topics = "src/v2/pages/TopicsPage/A.tsx";
    const reasons = reasonsOf([
      ...Array(26).fill(
        found(topics, "arbitrary-value", { message: "value w-[1px]." }),
      ),
      found(topics, "arbitrary-value", { message: "value h-[1px]." }),
      found(topics, "raw-element", { message: "HTML <button> instead" }),
      found("src/lib/a.ts", "vague-error", { source: '"Error",' }),
      found("src/lib/a.ts", "vague-error", { source: '"Error",' }),
      found("src/lib/a.ts", "vague-error", {
        source: '"Something went wrong"',
      }),
      found(topics, "outgoing-component", {
        message: "Loader is on its way out.",
      }),
      found(topics, "outgoing-component", {
        message: "Sheet is on its way out.",
      }),
      found("src/api/datasets/a.ts", "wrong-term", {
        message: '"NA" is not a term.',
      }),
      found("src/lib/a.ts", "hex-color"),
    ]);
    expect(reasons).toEqual({
      "Design mismatches":
        "27 one-off sizes, 3 vague error titles, 2 old loaders/panels and 3 others.",
      "Mismatch rate":
        "35 places in 1,000 lines of code. Highest in Topics (30), of the parts with at least 25 places.",
      "One-off sizes": "26 widths and 1 height. Most often in Topics (27).",
      "Low-contrast texts": "None found.",
      "Hand-built controls":
        "1 button built by hand. Most often in Topics (1).",
      "Vague error titles":
        "'Error' 2 times and 'Something went wrong' once. Most often in Shared parts (3).",
      "Old loaders/panels":
        "1 loading spinner and 1 side panel. Most often in Topics (2).",
      "Hand-typed colors":
        "Colors typed by hand in 1 file. Most often in Shared parts (1).",
      "Wrong words": "'NA' once. Most often in Datasets (1).",
    });
  });

  it("say so when nothing was found", () => {
    expect(new Set(Object.values(reasonsOf([])))).toEqual(
      new Set(["None found.", "0 places in 1,000 lines of code."]),
    );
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
    expect(
      calls.slice(0, 2).map(([url, { method }]) => `${method} ${url}`),
    ).toEqual([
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

  it("updates the dashboard tables after the report, and only warns when that fails", async () => {
    const log = vi.spyOn(console, "log").mockImplementation(() => {});
    const env = { OPIK_API_KEY: "key", OPIK_WORKSPACE: "ws" };
    const answer = (url: string) => {
      if (url.endsWith("/projects/retrieve")) return { id: "p" };
      if (url.includes("/traces?")) return { content: [] };
      if (url.includes("project_id=p")) return { content: dashboards };
      return {};
    };
    let dashboards = [
      dashboard("d0", "What changed", "Since 1 Dec 2026 | Change | Mostly in"),
      dashboard(
        "d1",
        "Where most of them are",
        "Part of Opik | Places on 1 Dec 2026",
      ),
      dashboard("d2", "Folders with the most", "Folder | Places on 1 Dec 2026"),
    ];
    const fetch = vi.fn(async (url: string) => Response.json(answer(url)));
    vi.stubGlobal("fetch", fetch);

    expect(await main([file], env)).toBe(0);
    expect(
      fetch.mock.calls.slice(-3).map(([url]) => url.split("/").at(-1)),
    ).toEqual(["d0", "d1", "d2"]);
    expect(log).toHaveBeenLastCalledWith(
      "Updated the tables on the dashboards.",
    );

    dashboards = [];
    const slackFile = path.join(dir, "slack.json");
    expect(await main([file, slackFile], env)).toBe(0);
    expect(log).toHaveBeenLastCalledWith(
      '::warning title=Dashboard tables not updated::no dashboard has a table called "What changed" or "Where most of them are" or "Folders with the most"',
    );
    expect(JSON.parse(readFileSync(slackFile, "utf8")).text).toContain(
      "<https://www.comet.com/opik/ws/projects/p/dashboards|",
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

  it.each(["fake-key\nsecond-line", "fake-key second-word"])(
    "stops before sending and never shows a broken key (%j)",
    async (apiKey) => {
      const fetch = vi.fn();
      vi.stubGlobal("fetch", fetch);

      const error = await main([file], {
        OPIK_API_KEY: apiKey,
        OPIK_WORKSPACE: "ws",
      }).catch(String);

      expect(error).toContain("Set it again");
      expect(error).not.toContain("fake-key");
      expect(fetch).not.toHaveBeenCalled();
    },
  );

  it("ignores spaces and line breaks around the key", async () => {
    const fetch = vi.fn(async () => new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetch);
    vi.spyOn(console, "log").mockImplementation(() => {});

    await main([file], { OPIK_API_KEY: " key\n", OPIK_WORKSPACE: "ws" });

    expect(fetch).toHaveBeenCalledWith(
      expect.any(String),
      expect.objectContaining({
        headers: expect.objectContaining({ authorization: "key" }),
      }),
    );
  });

  it("skips without a key, but fails with a key and no workspace", async () => {
    const fetch = vi.fn();
    vi.stubGlobal("fetch", fetch);
    vi.spyOn(console, "log").mockImplementation(() => {});

    expect(await main([file], {})).toBe(0);
    await expect(main([file], { OPIK_API_KEY: "key" })).rejects.toThrow(
      "OPIK_WORKSPACE is not set",
    );

    expect(fetch).not.toHaveBeenCalled();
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
    await expect(send(config, "/r", create, 0)).resolves.toMatchObject({
      status: 409,
    });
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
