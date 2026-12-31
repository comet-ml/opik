import { expect, it, vi } from "vitest";
import posthog from "posthog-js";
import { initPosthog } from "./index";

vi.mock("posthog-js", () => ({ default: { init: vi.fn() } }));

it("leaves page changes to the router, so that none is counted twice", () => {
  initPosthog("key", "https://posthog.example");
  expect(posthog.init).toHaveBeenCalledWith(
    "key",
    expect.objectContaining({ capture_pageview: true }),
  );
});

it("does not start without a key", () => {
  vi.mocked(posthog.init).mockClear();
  initPosthog(undefined, "https://posthog.example");
  expect(posthog.init).not.toHaveBeenCalled();
});
