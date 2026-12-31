#!/usr/bin/env node
import { readFileSync, realpathSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { v7 as uuidv7 } from "uuid";
import { CHECKS } from "./oort-report.mjs";

const DEFAULT_URL = "https://www.comet.com/opik/api";
const DEFAULT_PROJECT = "oort-drift";
const RETRY_DELAY_MS = 5000;

export function settings(env) {
  return {
    apiKey: env.OPIK_API_KEY || null,
    workspace: env.OPIK_WORKSPACE || null,
    url: (env.OPIK_URL_OVERRIDE || DEFAULT_URL).replace(/\/+$/, ""),
    projectName: env.OPIK_PROJECT_NAME || DEFAULT_PROJECT,
  };
}

// Opik charts scores by name: renaming one starts a new line on the chart.
export function scoresOf(report) {
  return [
    {
      name: "Total problems",
      value: report.total,
      reason:
        "All kinds of problems added up. Lower is better. A problem is a place in the code that doesn't follow our design system.",
    },
    {
      name: "Per 1000 lines",
      value: report.per_1k_lines,
      reason:
        "The best number to follow over time. Lower is better. It's the total compared with the size of the code, because Opik keeps growing.",
    },
    ...CHECKS.map(({ check, label, means }) => ({
      name: label,
      value: report.totals[check],
      reason: means,
    })),
    {
      name: "Possible copies",
      value: report.lookalike_files.total,
      reason:
        "Files that may copy a shared badge, card or dialog. Some may be fine, so they are not part of the total.",
    },
    {
      name: "Kept on purpose",
      value: report.kept_on_purpose.total,
      reason:
        "Rules broken on purpose, with the reason written down. Not part of the total.",
    },
  ];
}

export function buildTrace(report, { id, projectName, now }) {
  const time = now.toISOString();
  return {
    id,
    project_name: projectName,
    name: "oort-drift",
    start_time: time,
    end_time: time,
    input: { sha: report.sha, date: report.date },
    output: report,
    metadata: {
      method: report.method,
      files_checked: report.files_checked,
      lines_checked: report.lines_checked,
    },
    tags: ["oort-drift", report.method],
  };
}

export function buildScores(report, { id, projectName }) {
  return scoresOf(report).map((score) => ({
    id,
    project_name: projectName,
    ...score,
    source: "sdk",
  }));
}

// The first try can be saved even when its answer gets lost. The retry then
// creates the same trace id again and gets a 409, which means it is there.
export async function send(
  config,
  route,
  request,
  retryDelayMs = RETRY_DELAY_MS,
) {
  const headers = {
    "content-type": "application/json",
    authorization: config.apiKey,
  };
  if (config.workspace) headers["Comet-Workspace"] = config.workspace;
  for (let attempt = 1; ; attempt++) {
    const last = attempt === 2;
    let response;
    try {
      response = await fetch(`${config.url}${route}`, { ...request, headers });
    } catch (error) {
      if (last) throw error;
    }
    const alreadySaved =
      attempt > 1 && request.method === "POST" && response?.status === 409;
    if (response?.ok || alreadySaved) return;
    if (response && (response.status < 500 || last)) {
      throw new Error(
        `${request.method} ${route} failed with ${response.status}: ${await response.text()}`,
      );
    }
    await new Promise((resolve) => setTimeout(resolve, retryDelayMs));
  }
}

export async function main(argv, env) {
  const file = argv[0];
  if (!file) {
    console.log(
      "Usage: node scripts/oort-lint/send-to-opik.mjs <report.json>\n\n" +
        "Logs the drift report as one trace with a feedback score per number, so the\n" +
        "project's charts show each one over time. Reads OPIK_API_KEY, OPIK_WORKSPACE,\n" +
        `OPIK_URL_OVERRIDE (default ${DEFAULT_URL}) and OPIK_PROJECT_NAME (default ${DEFAULT_PROJECT}).`,
    );
    return 2;
  }
  const config = settings(env);
  if (!config.apiKey) {
    console.log("Oort drift report not sent: OPIK_API_KEY is not set.");
    return 0;
  }
  if (!config.workspace) {
    console.log(
      "Oort drift report not sent: OPIK_WORKSPACE is not set, and Opik needs it with an API key.",
    );
    return 0;
  }
  const report = JSON.parse(readFileSync(file, "utf8"));
  const id = uuidv7();
  const target = { id, projectName: config.projectName };
  await send(config, "/v1/private/traces", {
    method: "POST",
    body: JSON.stringify(buildTrace(report, { ...target, now: new Date() })),
  });
  await send(config, "/v1/private/traces/feedback-scores", {
    method: "PUT",
    body: JSON.stringify({ scores: buildScores(report, target) }),
  });
  console.log(
    `Oort drift report sent to Opik project "${config.projectName}" as trace ${id}.`,
  );
  return 0;
}

if (
  process.argv[1] &&
  realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)
) {
  main(process.argv.slice(2), process.env).then(
    (code) => {
      process.exitCode = code;
    },
    (error) => {
      console.error(error.message);
      process.exitCode = 1;
    },
  );
}
