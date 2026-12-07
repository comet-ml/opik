import {
  FINAL_LOG_TEMPLATE,
  REAL_LOGS_PLACEHOLDER,
} from "@/integrations/integration-logs";
import recordedRuns from "./demo-traces.json";

// Recorded from one run of each onboarding snippet with the Opik SDK. The Run
// button replays the run, so no LLM call is made.

type DemoTiming = {
  startOffsetMs: number;
  durationMs: number;
};

export type DemoSpan = DemoTiming & {
  key: string;
  parentKey: string | null;
  [field: string]: unknown;
};

export type DemoTrace = DemoTiming & {
  spans: DemoSpan[];
  [field: string]: unknown;
};

export type DemoRun = {
  scriptName: string;
  stdout: string[];
  traces: DemoTrace[];
};

const DEMO_RUNS = recordedRuns as Record<string, DemoRun>;

export const getDemoRun = (integrationId: string): DemoRun | undefined =>
  DEMO_RUNS[integrationId];

export const buildDemoConsoleLogs = (
  demoRun: DemoRun,
  installCommand: string,
) => [
  "Initializing Opik demo console",
  `%cmd% ${installCommand}`,
  `%cmd% python ${demoRun.scriptName}`,
  ...demoRun.stdout,
  REAL_LOGS_PLACEHOLDER,
  FINAL_LOG_TEMPLATE,
  "%cmd% sh shutdown_console.sh",
];
