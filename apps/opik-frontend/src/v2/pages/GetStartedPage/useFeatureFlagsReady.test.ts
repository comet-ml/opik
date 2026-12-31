import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { act, renderHook } from "@testing-library/react";
import useFeatureFlagsReady from "./useFeatureFlagsReady";

let answer: () => void;
const posthog = {
  __loaded: true,
  featureFlags: { hasLoadedFlags: false },
  onFeatureFlags: vi.fn((callback: () => void) => {
    answer = callback;
    return vi.fn();
  }),
};
let hasApiKeys: boolean;
vi.mock("@/hooks/useHasApiKeys", () => ({ default: () => hasApiKeys }));
vi.mock("posthog-js/react", () => ({ usePostHog: () => posthog }));

beforeEach(() => {
  hasApiKeys = true;
  vi.useFakeTimers();
  posthog.__loaded = true;
  posthog.featureFlags.hasLoadedFlags = false;
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const run = () => renderHook(() => useFeatureFlagsReady()).result;

it("waits until PostHog answers", () => {
  const result = run();
  expect(result.current).toBe(false);

  act(() => answer());
  expect(result.current).toBe(true);
});

it("stops waiting after a second when PostHog does not answer", () => {
  const result = run();
  act(() => vi.advanceTimersByTime(999));
  expect(result.current).toBe(false);

  act(() => vi.advanceTimersByTime(1));
  expect(result.current).toBe(true);
});

it("does not wait when the flags are there", () => {
  posthog.featureFlags.hasLoadedFlags = true;

  expect(run().current).toBe(true);
});

it("waits for a PostHog that has not started because config.js is late", () => {
  posthog.__loaded = false;
  const result = run();
  expect(result.current).toBe(false);

  act(() => answer());
  expect(result.current).toBe(true);
});

it.each([
  ["config.js came without a PostHog key", true, {}],
  ["there is no sign-in", false, undefined],
])("does not wait when %s", (_, withApiKeys, config) => {
  posthog.__loaded = false;
  hasApiKeys = withApiKeys;
  vi.stubGlobal("environmentVariablesOverwrite", config);

  expect(run().current).toBe(true);
});
