import { beforeEach, describe, expect, it } from "vitest";
import { waitFor } from "@testing-library/react";
import {
  COUNT_URL,
  PROJECT_ID,
  WORKSPACE,
  apiGet,
  mockTotal,
  optimizationsCalls,
  renderWithQueryClient,
} from "@/testing/optimizationQueries";
import { useOptimizationsExistence } from "./useOptimizationsExistence";

const renderExistence = () =>
  renderWithQueryClient(() =>
    useOptimizationsExistence({
      workspaceName: WORKSPACE,
      projectId: PROJECT_ID,
    }),
  );

describe("useOptimizationsExistence", () => {
  beforeEach(() => {
    apiGet.mockReset();
  });

  it.each([
    [0, true],
    [3, false],
  ])("with total %i sets isEmpty to %s", async (total, isEmpty) => {
    mockTotal(total);

    const { result } = renderExistence();

    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(result.current.isEmpty).toBe(isEmpty);
    expect(optimizationsCalls()).toEqual([
      [COUNT_URL, { workspace_name: WORKSPACE }],
    ]);
  });

  it("falls back to the table when the count fails", async () => {
    apiGet.mockRejectedValue(new Error("count unavailable"));

    const { result } = renderExistence();

    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(result.current.isEmpty).toBe(false);
  });
});
