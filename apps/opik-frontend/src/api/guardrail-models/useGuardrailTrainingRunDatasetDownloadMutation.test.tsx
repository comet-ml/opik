import React from "react";
import { describe, it, expect, vi, beforeEach } from "vitest";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";

const get = vi.fn();
const saveAs = vi.fn();
const toast = vi.fn();

vi.mock("@/api/api", () => ({
  default: { get: (...args: unknown[]) => get(...args) },
  GUARDRAIL_MODELS_REST_ENDPOINT: "/v1/private/guardrails/models/",
}));
vi.mock("file-saver", () => ({
  default: { saveAs: (...args: unknown[]) => saveAs(...args) },
}));
vi.mock("@/ui/use-toast", () => ({ useToast: () => ({ toast }) }));

import useGuardrailTrainingRunDatasetDownloadMutation from "./useGuardrailTrainingRunDatasetDownloadMutation";

const wrapper = ({ children }: { children: React.ReactNode }) => (
  <QueryClientProvider client={new QueryClient()}>
    {children}
  </QueryClientProvider>
);

const PARAMS = { modelId: "model-1", runId: "run-1" };

describe("useGuardrailTrainingRunDatasetDownloadMutation", () => {
  beforeEach(() => {
    get.mockReset();
    saveAs.mockReset();
    toast.mockReset();
  });

  it("asks for the run's own file as a blob and saves it as train-<runId>.jsonl", async () => {
    const blob = new Blob(['{"text":"a","label":"yes"}\n'], {
      type: "application/x-ndjson",
    });
    get.mockResolvedValueOnce({ data: blob });

    const { result } = renderHook(
      () => useGuardrailTrainingRunDatasetDownloadMutation(),
      { wrapper },
    );
    result.current.mutate(PARAMS);

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(get).toHaveBeenCalledWith(
      "/v1/private/guardrails/models/model-1/runs/run-1/dataset",
      { responseType: "blob" },
    );
    expect(saveAs).toHaveBeenCalledWith(blob, "train-run-1.jsonl");
    expect(toast).not.toHaveBeenCalled();
  });

  it("says the dataset is gone on a 404 and saves nothing", async () => {
    get.mockRejectedValueOnce({ response: { status: 404 } });

    const { result } = renderHook(
      () => useGuardrailTrainingRunDatasetDownloadMutation(),
      { wrapper },
    );
    result.current.mutate(PARAMS);

    await waitFor(() => expect(result.current.isError).toBe(true));
    expect(saveAs).not.toHaveBeenCalled();
    expect(toast).toHaveBeenCalledWith(
      expect.objectContaining({
        description: "The dataset is no longer available.",
        variant: "destructive",
      }),
    );
  });

  it("shows the usual error on any other failure", async () => {
    get.mockRejectedValueOnce({
      response: { status: 500 },
      message: "Request failed with status code 500",
    });

    const { result } = renderHook(
      () => useGuardrailTrainingRunDatasetDownloadMutation(),
      { wrapper },
    );
    result.current.mutate(PARAMS);

    await waitFor(() => expect(result.current.isError).toBe(true));
    expect(toast).toHaveBeenCalledWith(
      expect.objectContaining({
        description: "Request failed with status code 500",
        variant: "destructive",
      }),
    );
  });
});
