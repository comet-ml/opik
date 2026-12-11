/**
 * Integration tests for the TypeScript local runner.
 *
 * Test 1 (basic): register echo agent, create job, verify job result and trace output.
 * Test 2 (mask):  register echo_config agent, create mask, create job with
 *                 mask_id, verify the mask value appears in the job result and trace output.
 *
 * Requires a running Opik backend (local or cloud).
 */
import { describe, it, expect, beforeAll, afterAll } from "vitest";
import { spawn, type ChildProcess } from "node:child_process";
import crypto from "node:crypto";
import path from "node:path";
import { Opik } from "@/index";
import { ConfigManager } from "@/agent-config";
import {
  shouldRunIntegrationTests,
  getIntegrationTestStatus,
} from "../api/shouldRunIntegrationTests";

const shouldRunApiTests = shouldRunIntegrationTests();
const SDK_ROOT = path.resolve(__dirname, "../../..");
const ECHO_APP = path.join(__dirname, "echo_app.ts");
// The SDK's own tsx, installed by npm ci. `npx tsx` would fetch it from the registry on every run, and
// that download used to eat the registration budget on a slow day.
const TSX = path.join(SDK_ROOT, "node_modules", ".bin", "tsx");
const PROJECT_NAME = `ts-runner-e2e-${Date.now()}`;

const JOB_COMPLETION_TIMEOUT = 30_000;
const TRACE_PROPAGATION_TIMEOUT = 30_000;
const AGENT_REGISTRATION_TIMEOUT = 10_000;
const RUNNER_STARTUP_TIMEOUT = 15_000;

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Thrown by a poll function to stop polling: the outcome is known and it is not the one waited for. */
class GiveUp extends Error {}

/**
 * Polls until fn returns a value. A null is "not yet"; any other error is "not yet" too (a request to a
 * backend still warming up), remembered for the timeout message; a GiveUp ends the poll at once.
 */
async function poll<T>(
  fn: () => Promise<T | null>,
  timeoutMs: number,
  what: string,
  intervalMs = 500
): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  let lastError: unknown;
  while (Date.now() < deadline) {
    try {
      const result = await fn();
      if (result !== null) return result;
    } catch (error) {
      if (error instanceof GiveUp) throw error;
      lastError = error;
    }
    await sleep(intervalMs);
  }
  const last = lastError instanceof Error ? `; last error: ${lastError.message}` : "";
  throw new Error(`${what}: timed out after ${timeoutMs}ms${last}`);
}

describe.skipIf(!shouldRunApiTests)("Runner Integration Tests", () => {
  let client: Opik;
  let projectId: string;
  let runnerId: string;
  let runnerProcess: ChildProcess;
  let runnerExit: string | null = null;
  let outputLines: string[] = [];

  beforeAll(async () => {
    console.log(getIntegrationTestStatus());
    if (!shouldRunApiTests) return;

    client = new Opik({ projectName: PROJECT_NAME });

    // Ensure project exists
    try {
      await client.api.projects.createProject({ name: PROJECT_NAME });
    } catch {
      // Project may already exist
    }

    const project = await client.api.projects.retrieveProject({
      name: PROJECT_NAME,
    });
    projectId = project.id!;

    // Create pairing session and activate via HMAC
    const activationKey = crypto.randomBytes(32);
    const runnerName = `ts-e2e-runner-${Date.now()}`;

    const session = await client.api.pairing.createPairingSession({
      projectId,
      activationKey: activationKey.toString("base64"),
      type: "endpoint",
    });

    // Compute HMAC-SHA256(activationKey, sessionIdBytes || SHA256(runnerNameBytes))
    const sessionUuid = session.sessionId!;
    const uuidHex = sessionUuid.replace(/-/g, "");
    const sessionIdBytes = Buffer.from(uuidHex, "hex");
    const runnerNameHash = crypto.createHash("sha256").update(runnerName, "utf-8").digest();
    const message = Buffer.concat([sessionIdBytes, runnerNameHash]);
    const hmac = crypto.createHmac("sha256", activationKey).update(message).digest();

    await client.api.pairing.activatePairingSession(sessionUuid, {
      runnerName,
      hmac: hmac.toString("base64"),
    });
    runnerId = session.runnerId!;

    // Build env for the subprocess
    const env: Record<string, string> = {
      ...process.env as Record<string, string>,
      OPIK_RUNNER_MODE: "true",
      OPIK_RUNNER_ID: runnerId,
      OPIK_PROJECT_NAME: PROJECT_NAME,
    };

    if (process.env.OPIK_URL_OVERRIDE) {
      env.OPIK_URL_OVERRIDE = process.env.OPIK_URL_OVERRIDE;
    }
    if (process.env.OPIK_API_KEY) {
      env.OPIK_API_KEY = process.env.OPIK_API_KEY;
    }
    if (process.env.OPIK_WORKSPACE) {
      env.OPIK_WORKSPACE = process.env.OPIK_WORKSPACE;
    }

    // Spawn echo_app.ts with tsx
    outputLines = [];
    runnerExit = null;
    runnerProcess = spawn(TSX, [ECHO_APP], {
      env,
      cwd: SDK_ROOT,
      stdio: ["pipe", "pipe", "pipe"],
    });
    runnerProcess.on("error", (error) => {
      runnerExit = `failed to start: ${error.message}`;
    });
    runnerProcess.on("exit", (code, signal) => {
      runnerExit = `exited with code ${code}, signal ${signal}`;
    });

    runnerProcess.stdout?.on("data", (chunk: Buffer) => {
      const lines = chunk.toString().split("\n").filter(Boolean);
      outputLines.push(...lines);
    });

    runnerProcess.stderr?.on("data", (chunk: Buffer) => {
      const lines = chunk.toString().split("\n").filter(Boolean);
      outputLines.push(...lines);
    });

    // Wait for both agents to be registered: the process has to start (tsx, the SDK) and register first,
    // so the wait is the startup allowance plus the registration one. A process that died is reported at
    // once, with what it printed.
    await poll(async () => {
      if (runnerExit) {
        throw new GiveUp(`runner ${runnerExit}\nrunner output:\n${outputLines.join("\n")}`);
      }
      const runnersPage = await client.api.runners.listRunners({
        projectId,
        size: 50,
      });
      const registeredNames = new Set<string>();
      if (runnersPage.content) {
        for (const runner of runnersPage.content) {
          if (runner.id !== runnerId) continue;
          if (runner.agents) {
            for (const agent of runner.agents) {
              if (agent.name) registeredNames.add(agent.name);
            }
          }
        }
      }
      if (registeredNames.has("echo") && registeredNames.has("echo_config")) {
        return true;
      }
      return null;
    }, RUNNER_STARTUP_TIMEOUT + AGENT_REGISTRATION_TIMEOUT, "agent registration").catch((error) => {
      throw new Error(`${(error as Error).message}\nrunner output:\n${outputLines.join("\n")}`);
    });
  }, RUNNER_STARTUP_TIMEOUT + AGENT_REGISTRATION_TIMEOUT + 10_000);

  afterAll(async () => {
    if (runnerProcess) {
      runnerProcess.kill("SIGTERM");
      await new Promise<void>((resolve) => {
        const timeout = setTimeout(() => {
          runnerProcess.kill("SIGKILL");
          resolve();
        }, 3_000);
        runnerProcess.on("exit", () => {
          clearTimeout(timeout);
          resolve();
        });
      });
    }
    if (client) {
      await client.flush();
    }
    if (client && projectId) {
      await client.api.projects.deleteProjectById(projectId).catch(() => {});
    }
  });

  it(
    "should execute a job and produce a trace",
    async () => {
      const message = `hello-e2e-${Date.now()}`;

      // Submit a job
      await client.api.runners.createJob({
        agentName: "echo",
        inputs: { message },
        projectId,
      });

      // Wait for job completion
      const completedJob = await poll(async () => {
        const page = await client.api.runners.listJobs(runnerId, {
          size: 20,
        });
        if (page.content) {
          for (const job of page.content) {
            if (job.inputs && JSON.stringify(job.inputs).includes(message)) {
              if (job.status === "failed") {
                throw new GiveUp(`Job failed: ${JSON.stringify(job.error ?? job)}`);
              }
              if (job.status === "completed") {
                return job;
              }
            }
          }
        }
        return null;
      }, JOB_COMPLETION_TIMEOUT, "job completion");

      expect(completedJob).toBeDefined();
      expect(completedJob.result).toBeDefined();
      expect(JSON.stringify(completedJob.result)).toContain(`echo: ${message}`);

      // Wait for trace propagation
      const trace = await poll(async () => {
        const page = await client.api.traces.getTracesByProject({
          projectName: PROJECT_NAME,
          size: 20,
        });
        if (page.content) {
          for (const t of page.content) {
            if (
              t.input &&
              JSON.stringify(t.input).includes(message) &&
              t.output
            ) {
              return t;
            }
          }
        }
        return null;
      }, TRACE_PROPAGATION_TIMEOUT, "trace propagation");

      expect(trace).toBeDefined();
      expect(JSON.stringify(trace.output)).toContain(`echo: ${message}`);
    },
    JOB_COMPLETION_TIMEOUT + TRACE_PROPAGATION_TIMEOUT + 5_000
  );

  it(
    "should apply mask values via agent config context",
    async () => {
      const message = `mask-e2e-${Date.now()}`;
      const customGreeting = `custom-greeting-${Date.now()}`;

      // Create a blueprint with a default greeting
      const manager = new ConfigManager(PROJECT_NAME, client);
      await manager.createBlueprint({
        values: [
          { key: "greeting", value: "default-greeting", type: "string" },
        ],
      });

      // Create a mask that overrides the greeting
      const maskId = await manager.createMask({
        values: [
          { key: "greeting", value: customGreeting, type: "string" },
        ],
      });

      // Submit a job with the mask
      await client.api.runners.createJob({
        agentName: "echo_config",
        inputs: { message },
        projectId,
        maskId,
      });

      // Wait for job completion
      const completedJob = await poll(async () => {
        const page = await client.api.runners.listJobs(runnerId, {
          size: 20,
        });
        if (page.content) {
          for (const job of page.content) {
            if (job.inputs && JSON.stringify(job.inputs).includes(message)) {
              if (job.status === "failed") {
                throw new GiveUp(`Job failed: ${JSON.stringify(job.error ?? job)}`);
              }
              if (job.status === "completed") {
                return job;
              }
            }
          }
        }
        return null;
      }, JOB_COMPLETION_TIMEOUT, "job completion");

      expect(completedJob).toBeDefined();
      expect(completedJob.result).toBeDefined();
      expect(JSON.stringify(completedJob.result)).toContain(customGreeting);

      // Wait for trace propagation
      const trace = await poll(async () => {
        const page = await client.api.traces.getTracesByProject({
          projectName: PROJECT_NAME,
          size: 20,
        });
        if (page.content) {
          for (const t of page.content) {
            if (
              t.input &&
              JSON.stringify(t.input).includes(message) &&
              t.output
            ) {
              return t;
            }
          }
        }
        return null;
      }, TRACE_PROPAGATION_TIMEOUT, "trace propagation");

      expect(trace).toBeDefined();
      expect(JSON.stringify(trace.output)).toContain(customGreeting);
    },
    JOB_COMPLETION_TIMEOUT + TRACE_PROPAGATION_TIMEOUT + 5_000
  );
});
