import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as Sentry from "@sentry/react";

vi.mock("@sentry/react", () => ({
  init: vi.fn(),
  browserTracingIntegration: vi.fn(),
}));
const build = vi.hoisted(() => ({ sentryEnabled: true }));

vi.mock("@/config", () => ({
  get IS_SENTRY_ENABLED() {
    return build.sentryEnabled;
  },
  SENTRY_DSN: "https://key@sentry.example/1",
  SENTRY_MODE: "test",
}));
vi.mock("@/plugins/comet/analytics/gtm", () => ({ initGTM: vi.fn() }));
vi.mock("@/plugins/comet/analytics/reo", () => ({ initReo: vi.fn() }));
vi.mock("@/plugins/comet/posthog", () => ({ initPosthog: vi.fn() }));
vi.mock("./analytics", () => ({ initAnalytics: vi.fn() }));
vi.mock("@/plugins/comet/utils", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/plugins/comet/utils")>()),
  loadScript: vi.fn(() => Promise.resolve()),
}));

const startWithConfig = async (config?: {
  PRODUCTION: boolean;
  ON_PREMISE?: boolean;
}) => {
  window.environmentVariablesOverwrite =
    config as typeof window.environmentVariablesOverwrite;
  await import("./init");
  await Promise.resolve();
};

describe("Sentry startup", () => {
  beforeEach(() => {
    vi.resetModules();
    vi.mocked(Sentry.init).mockClear();
    build.sentryEnabled = true;
  });

  afterEach(() => {
    delete window.environmentVariablesOverwrite;
  });

  it("starts on Comet Cloud", async () => {
    await startWithConfig({ PRODUCTION: true });
    expect(Sentry.init).toHaveBeenCalledOnce();
  });

  it("does not start when the build has Sentry off", async () => {
    build.sentryEnabled = false;
    await startWithConfig({ PRODUCTION: true });
    expect(Sentry.init).not.toHaveBeenCalled();
  });

  it("does not start on an on-premise install", async () => {
    await startWithConfig({ PRODUCTION: true, ON_PREMISE: true });
    expect(Sentry.init).not.toHaveBeenCalled();
  });

  it("does not start when config.js sets nothing", async () => {
    await startWithConfig();
    expect(Sentry.init).not.toHaveBeenCalled();
  });
});
