import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { act, renderHook } from "@testing-library/react";
import useAnalyticsStore from "@/store/AnalyticsStore";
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
  useAnalyticsStore.setState({ isReady: false });
  vi.useFakeTimers();
  posthog.__loaded = true;
  posthog.featureFlags.hasLoadedFlags = false;
});
afterEach(() => {
  vi.useRealTimers();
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

it("stops waiting when the config arrives without a PostHog key", () => {
  posthog.__loaded = false;
  const result = run();
  expect(result.current).toBe(false);

  act(() => useAnalyticsStore.setState({ isReady: true }));
  expect(result.current).toBe(true);
});

it("does not wait on an Opik without sign-in", () => {
  posthog.__loaded = false;
  hasApiKeys = false;

  expect(run().current).toBe(true);
});
