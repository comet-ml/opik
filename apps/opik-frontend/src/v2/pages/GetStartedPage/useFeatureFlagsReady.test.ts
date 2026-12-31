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
vi.mock("posthog-js/react", () => ({ usePostHog: () => posthog }));

beforeEach(() => {
  vi.useFakeTimers();
  posthog.__loaded = true;
  posthog.featureFlags.hasLoadedFlags = false;
});
afterEach(() => vi.useRealTimers());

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

it("does not wait when the flags are there or PostHog never started", () => {
  posthog.featureFlags.hasLoadedFlags = true;
  expect(run().current).toBe(true);

  posthog.featureFlags.hasLoadedFlags = false;
  posthog.__loaded = false;
  expect(run().current).toBe(true);
});
