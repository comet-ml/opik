import { beforeEach, describe, expect, it } from "vitest";
import { waitFor } from "@testing-library/react";
import {
  COUNT_URL,
  PROJECT_ID,
  apiGet,
  mockTotal,
  optimizationsCalls,
  renderWithQueryClient,
} from "@/testing/optimizationQueries";
import useProjectOnboardingStats from "./useProjectOnboardingStats";

describe("useProjectOnboardingStats", () => {
  beforeEach(() => {
    apiGet.mockReset();
  });

  it("reads the optimizations count without page params", async () => {
    mockTotal(3);

    const { result } = renderWithQueryClient(() =>
      useProjectOnboardingStats(PROJECT_ID),
    );

    await waitFor(() =>
      expect(result.current).toEqual({
        traceCount: 3,
        experimentCount: 3,
        optimizationCount: 3,
      }),
    );
    expect(optimizationsCalls()).toEqual([[COUNT_URL, undefined]]);
  });
});
