#!/usr/bin/env node
import { readFileSync, realpathSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { v7 as uuidv7 } from "uuid";
import { reportToCompareWith, slackMessage } from "./drift-changes.mjs";
import { refreshTables } from "./drift-tables.mjs";
import {
  CHECKS,
  MIN_PLACES_FOR_RATE,
  number,
  readableDate,
  toProductSummary,
} from "./oort-report.mjs";

const DEFAULT_URL = "https://www.comet.com/opik/api";
const DEFAULT_PROJECT = "oort-drift";
const RETRY_DELAY_MS = 5000;

export function settings(env) {
  return {
    apiKey: env.OPIK_API_KEY?.trim() || null,
    workspace: env.OPIK_WORKSPACE || null,
    url: (env.OPIK_URL_OVERRIDE || DEFAULT_URL).replace(/\/+$/, ""),
    projectName: env.OPIK_PROJECT_NAME || DEFAULT_PROJECT,
  };
}

function list(items) {
  return items.length > 1
    ? `${items.slice(0, -1).join(", ")} and ${items.at(-1)}`
    : items.join("");
}

const counted = (kinds) =>
  list(
    kinds.map(
      ([kind, n]) => `${number(n)} ${n === 1 ? kind.replace(/s$/, "") : kind}`,
    ),
  );
const quoted = (kinds) =>
  list(
    kinds.map(
      ([kind, n]) => `'${kind}' ${n === 1 ? "once" : `${number(n)} times`}`,
    ),
  );

const MADE_OF = {
  "arbitrary-value": ({ kinds }) => counted(kinds),
  "light-slate-text": ({ files }) =>
    `Texts and icons in too light a grey, in ${counted([["files", files]])}`,
  "raw-element": ({ kinds }) => `${counted(kinds)} built by hand`,
  "vague-error": ({ kinds }) => quoted(kinds),
  "outgoing-component": ({ kinds }) => counted(kinds),
  "hex-color": ({ files }) =>
    `Colors typed by hand in ${counted([["files", files]])}`,
  "wrong-term": ({ kinds }) => quoted(kinds),
};

function why(check, breakdown) {
  if (!breakdown.parts.length) return "None found.";
  const parts = breakdown.parts
    .slice(0, 3)
    .map(([part, n]) => `${part} (${number(n)})`);
  return `${MADE_OF[check](breakdown)}. Most often in ${list(parts)}.`;
}

function whyTotal({ total, totals }) {
  const ranked = CHECKS.map(({ check, label }) => [label, totals[check]])
    .filter(([, n]) => n)
    .sort((a, b) => b[1] - a[1]);
  if (!ranked.length) return "None found.";
  const top = ranked.slice(0, 3);
  const rest = total - top.reduce((sum, [, n]) => sum + n, 0);
  return `${list([
    ...top.map(([label, n]) => `${number(n)} ${label.toLowerCase()}`),
    ...(rest ? [`${number(rest)} others`] : []),
  ])}.`;
}

function whyRate({ total, lines_checked, parts_by_rate }) {
  const highest = parts_by_rate
    .slice(0, 3)
    .map(({ part, per_1k_lines }) => `${part} (${per_1k_lines})`);
  return [
    `${number(total)} places in ${number(lines_checked)} lines of code.`,
    ...(highest.length
      ? [
          `Highest in ${list(highest)}, of the parts with at least ${MIN_PLACES_FOR_RATE} places.`,
        ]
      : []),
  ].join(" ");
}

// Opik charts scores by name: renaming one starts a new line on the chart.
export function scoresOf(report) {
  return [
    {
      name: "Design mismatches",
      value: report.total,
      reason: whyTotal(report),
    },
    {
      name: "Mismatch rate",
      value: report.per_1k_lines,
      reason: whyRate(report),
    },
    ...CHECKS.filter(({ summaryOnly }) => !summaryOnly).map(
      ({ check, label }) => ({
        name: label,
        value: report.totals[check],
        reason: why(check, report.breakdown[check]),
      }),
    ),
  ];
}

export function buildTrace(report, { id, projectName, now }) {
  const time = now.toISOString();
  return {
    id,
    project_name: projectName,
    name: "Design drift check",
    start_time: time,
    end_time: time,
    // Opik shows fields with these two names as formatted text. Anything else
    // shows up as raw data.
    input: {
      question: `How well did Opik follow its design system on ${readableDate(report.date)}?`,
    },
    output: { answer: toProductSummary(report) },
    metadata: report,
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
    if (response?.ok || alreadySaved) return response;
    if (response && (response.status < 500 || last)) {
      throw new Error(
        `${request.method} ${route} failed with ${response.status}: ${await response.text()}`,
      );
    }
    await new Promise((resolve) => setTimeout(resolve, retryDelayMs));
  }
}

export async function main(argv, env) {
  const [file, slackFile] = argv;
  if (!file) {
    console.log(
      "Usage: node scripts/oort-lint/send-to-opik.mjs <report.json> [<slack.json>]\n\n" +
        "Logs the drift report as one trace with a feedback score per number, so the\n" +
        "project's charts show each one over time. Then updates the tables on the\n" +
        "project's dashboards, and writes a Slack message to slack.json if it's given.\n" +
        "Reads OPIK_API_KEY, OPIK_WORKSPACE,\n" +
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
    throw new Error(
      "Oort drift report not sent: OPIK_WORKSPACE is not set, and Opik needs it with an API key.",
    );
  }
  // fetch repeats a header it can't send in its error, and CI logs are public.
  if (!/^[\x21-\x7e]+$/.test(config.apiKey)) {
    throw new Error(
      "OPIK_API_KEY has a space, a line break or another character that a key can't have. Set it again.",
    );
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
  // The report is saved by now. Failing here would invite a re-run, and that
  // would save it twice.
  try {
    const call = async (route, request) =>
      (await send(config, route, request)).json();
    const project = await call("/v1/private/projects/retrieve", {
      method: "POST",
      body: JSON.stringify({ name: config.projectName }),
    });
    const before = await reportToCompareWith(report, project.id, call);
    if (slackFile) {
      const dashboards = `${config.url.replace(/\/api$/, "")}/${config.workspace}/projects/${project.id}/dashboards`;
      const text = slackMessage(before, report, dashboards);
      writeFileSync(slackFile, JSON.stringify({ text }));
    }
    await refreshTables(report, before, project.id, call);
    console.log("Updated the tables on the dashboards.");
  } catch (error) {
    console.log(
      `::warning title=Dashboard tables not updated::${error.message}`,
    );
  }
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
