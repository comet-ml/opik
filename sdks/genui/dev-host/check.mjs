import { spawn } from "node:child_process";
import { mkdirSync } from "node:fs";
import path from "node:path";
import puppeteer from "puppeteer-core";
import { chromePath } from "../scripts/chrome.mjs";
import { frame } from "./checks/frame.mjs";
import { createHarness } from "./checks/harness.mjs";
import { libraries } from "./checks/libraries.mjs";
import { sandbox } from "./checks/sandbox.mjs";
import { state } from "./checks/state.mjs";
import { table } from "./checks/table.mjs";

const GROUPS = { sandbox, libraries, table, state, frame };
const selected = process.argv.slice(2);
const unknownGroups = selected.filter((name) => !(name in GROUPS));
if (unknownGroups.length) {
  console.error(
    `unknown group ${unknownGroups.join(", ")}; the groups are ${Object.keys(GROUPS).join(", ")}`,
  );
  process.exit(2);
}

const here = path.dirname(new URL(import.meta.url).pathname);
const shots = path.join(here, "screenshots");
mkdirSync(shots, { recursive: true });
const port = 5196;
const executablePath = await chromePath();
const preview = spawn(
  "npx",
  ["vite", "preview", "--port", String(port), "--strictPort"],
  { cwd: here, stdio: "ignore" },
);

let results = {};
let failures = [];
let browser;
try {
  await new Promise((r) => setTimeout(r, 2000));
  browser = await puppeteer.launch({ executablePath, headless: true });
  const page = await browser.newPage();
  await page.setViewport({ width: 1400, height: 900 });
  const h = createHarness({ page, port, shots });
  ({ results, failures } = h);
  const { logs, expect } = h;
  for (const [name, run] of Object.entries(GROUPS)) {
    if (selected.length && !selected.includes(name)) continue;
    try {
      await run(h);
    } catch (error) {
      failures.push(
        `${name} threw: ${error instanceof Error ? error.message : error}`,
      );
    }
  }

  const unexpected = logs.filter(
    (l) =>
      /^(error|pageerror)/.test(l) &&
      !/favicon|probe-|Content Security Policy|TrustedHTML|TrustedScript|EvalError|unsafe-eval|boom|flood|first callback|late callback|Failed to load resource|Failed to fetch/.test(
        l,
      ),
  );
  expect("no unexpected console errors", unexpected.length === 0, unexpected);
} catch (error) {
  failures.push(`threw: ${error instanceof Error ? error.message : error}`);
} finally {
  await browser?.close();
  preview.kill();
}
console.log(JSON.stringify({ results, failures }, null, 2));
process.exit(failures.length ? 1 : 0);
