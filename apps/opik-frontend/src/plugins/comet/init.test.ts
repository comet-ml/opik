import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as Sentry from "@sentry/react";

vi.mock("@sentry/react", () => ({
  init: vi.fn(),
  tanstackRouterBrowserTracingIntegration: vi.fn(),
}));
vi.mock("@/v2/router", () => ({ router: {} }));
vi.mock("@/plugins/comet/analytics/gtm", () => ({ initGTM: vi.fn() }));
vi.mock("@/plugins/comet/analytics/reo", () => ({ initReo: vi.fn() }));
vi.mock("@/plugins/comet/posthog", () => ({ initPosthog: vi.fn() }));
vi.mock("./analytics", () => ({ initAnalytics: vi.fn() }));
vi.mock("@/plugins/comet/utils", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/plugins/comet/utils")>()),
  loadScript: vi.fn(() => Promise.resolve()),
}));

const startWithConfig = async (config: {
  PRODUCTION: boolean;
  OPIK_FE_SENTRY_DSN?: string;
  ON_PREMISE?: boolean;
}) => {
  window.environmentVariablesOverwrite =
    config as typeof window.environmentVariablesOverwrite;
  await import("./init");
  await Promise.resolve();
};

const DSN = "https://key@sentry.example/1";

describe("Sentry startup", () => {
  beforeEach(() => {
    vi.resetModules();
    vi.mocked(Sentry.init).mockClear();
  });

  afterEach(() => {
    delete window.environmentVariablesOverwrite;
  });

  it("starts on Comet Cloud", async () => {
    await startWithConfig({ PRODUCTION: true, OPIK_FE_SENTRY_DSN: DSN });
    expect(Sentry.init).toHaveBeenCalledWith(
      expect.objectContaining({ dsn: DSN }),
    );
  });

  it("does not start without a DSN in config.js", async () => {
    await startWithConfig({ PRODUCTION: true });
    expect(Sentry.init).not.toHaveBeenCalled();
  });

  it("does not start on an on-premise install", async () => {
    await startWithConfig({
      PRODUCTION: true,
      ON_PREMISE: true,
      OPIK_FE_SENTRY_DSN: DSN,
    });
    expect(Sentry.init).not.toHaveBeenCalled();
  });

  it("does not start outside production", async () => {
    await startWithConfig({ PRODUCTION: false, OPIK_FE_SENTRY_DSN: DSN });
    expect(Sentry.init).not.toHaveBeenCalled();
  });
});
