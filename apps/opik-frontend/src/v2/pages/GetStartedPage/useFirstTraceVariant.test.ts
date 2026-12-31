import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { act, renderHook } from "@testing-library/react";

type Context = { errorsLoading?: boolean };

let hasApiKeys: boolean;
let answer: (context?: Context) => void;
const posthog = {
  __loaded: true,
  featureFlags: { hasLoadedFlags: false },
  getFeatureFlag: vi.fn(() => "test"),
  onFeatureFlags: (
    callback: (flags: string[], variants: object, context?: Context) => void,
  ) => {
    answer = (context) => callback([], {}, context);
    return () => {};
  },
};
vi.mock("@/hooks/useHasApiKeys", () => ({ default: () => hasApiKeys }));
vi.mock("posthog-js/react", () => ({
  usePostHog: () => posthog,
  useFeatureFlagVariantKey: () => undefined,
}));

// The decision lives in the module, so each test loads it again.
let visit: () => { result: { current: string }; unmount: () => void };
let setConfigLoaded: () => void;

beforeEach(async () => {
  vi.resetModules();
  posthog.getFeatureFlag.mockReset().mockReturnValue("test");
  vi.useFakeTimers();
  hasApiKeys = true;
  posthog.__loaded = true;
  posthog.featureFlags.hasLoadedFlags = false;
  const { default: useFirstTraceVariant } =
    await import("./useFirstTraceVariant");
  const { default: useAnalyticsStore } = await import("@/store/AnalyticsStore");
  visit = () => renderHook(() => useFirstTraceVariant());
  setConfigLoaded = () => useAnalyticsStore.setState({ isReady: true });
});
afterEach(() => vi.useRealTimers());

const wait = (ms: number) => act(() => vi.advanceTimersByTime(ms));
const expectNotCounted = () =>
  expect(posthog.getFeatureFlag).not.toHaveBeenCalled();

it("waits for PostHog and then uses its variant", () => {
  const { result } = visit();
  expect(result.current).toBe("waiting");

  act(() => answer());
  expect(result.current).toBe("test");
  expect(posthog.getFeatureFlag).toHaveBeenCalledWith("onboarding-first-trace");
});

it("does not wait when the flags are there", () => {
  posthog.featureFlags.hasLoadedFlags = true;

  expect(visit().result.current).toBe("test");
});

it("keeps the control page after a slow answer, also when coming back", () => {
  const { result, unmount } = visit();
  wait(999);
  expect(result.current).toBe("waiting");
  wait(1);
  expect(result.current).toBe("control");

  act(() => answer());
  posthog.featureFlags.hasLoadedFlags = true;
  expect(result.current).toBe("control");

  unmount();
  expect(visit().result.current).toBe("control");
  expectNotCounted();
});

it("keeps the control page when the first answer failed", () => {
  const { result } = visit();
  act(() => answer({ errorsLoading: true }));
  expect(result.current).toBe("control");

  act(() => answer());
  expect(result.current).toBe("control");
  expectNotCounted();
});

it("keeps the test page when the flag changes later", () => {
  const { result, unmount } = visit();
  act(() => answer());
  posthog.getFeatureFlag.mockReturnValue("control");
  act(() => answer());
  unmount();

  expect(result.current).toBe("test");
  expect(visit().result.current).toBe("test");
});

it("waits for a PostHog that has not started because config.js is late", () => {
  posthog.__loaded = false;
  const { result } = visit();
  expect(result.current).toBe("waiting");

  act(() => answer());
  expect(result.current).toBe("test");
});

it("stops waiting when the config arrives without a PostHog key", () => {
  posthog.__loaded = false;
  const { result } = visit();

  act(() => setConfigLoaded());
  expect(result.current).toBe("control");
  expectNotCounted();
});

it("does not wait on an Opik without sign-in", () => {
  posthog.__loaded = false;
  hasApiKeys = false;

  expect(visit().result.current).toBe("control");
});
