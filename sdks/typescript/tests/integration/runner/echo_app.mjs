/**
 * Agent app used by the runner integration tests.
 *
 * Contains two entrypoints:
 * - echo: basic echo function
 * - echo_config: echo with a configurable greeting (used in mask tests)
 *
 * Imports the SDK by its package name, as a user does: node resolves it through
 * the package's `exports` to the build (`npm run build`), so no TypeScript is
 * transpiled at startup and the agents register fast.
 */

import process from "node:process";
import { Opik, track } from "opik";

const echo = track(
  { entrypoint: true, name: "echo", params: [{ name: "message", type: "string" }] },
  async (message) => {
    return `echo: ${message}`;
  }
);

const echo_config = track(
  { entrypoint: true, name: "echo_config", params: [{ name: "message", type: "string" }] },
  async (message) => {
    const client = new Opik();
    await client.createConfig({ greeting: "default-greeting" });
    const cfg = await client.getOrCreateConfig({
      fallback: { greeting: "fallback-greeting" },
    });
    return `${cfg.greeting}: ${message}`;
  }
);

// Keep the process alive until killed by the test harness (SIGTERM via afterAll).
// process.stdin.resume() holds the event loop open regardless of timer unref state.
process.stdin.resume();

process.on("unhandledRejection", (err) => {
  console.error("Unhandled rejection in echo_app:", err);
});

void echo;
void echo_config;
