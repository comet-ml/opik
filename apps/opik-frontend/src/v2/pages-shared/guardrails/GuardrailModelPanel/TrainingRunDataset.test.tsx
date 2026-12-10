import React from "react";
import { describe, expect, it, vi, beforeEach } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";

import {
  GUARDRAIL_TRAINING_RUN_STATUS,
  GuardrailTrainingRun,
} from "@/types/guardrails";

const mutate = vi.fn();

vi.mock(
  "@/api/guardrail-models/useGuardrailTrainingRunDatasetDownloadMutation",
  () => ({
    default: () => ({ mutate, isPending: false }),
  }),
);

import TrainingRunDataset from "./TrainingRunDataset";

const run = (
  patch: Partial<GuardrailTrainingRun> = {},
): GuardrailTrainingRun => ({
  id: "run-1",
  model_id: "model-1",
  status: GUARDRAIL_TRAINING_RUN_STATUS.COMPLETED,
  attempt: 1,
  created_at: "2026-12-01T10:00:00Z",
  created_by: "admin",
  last_updated_at: "2026-12-01T10:00:00Z",
  last_updated_by: "admin",
  ...patch,
});

describe("TrainingRunDataset", () => {
  beforeEach(() => mutate.mockReset());

  it("shows the dataset's stats when the run recorded them", () => {
    render(
      <TrainingRunDataset
        run={run({
          metadata: {
            dataset: { rows: 300, rows_yes: 150, rows_no: 150, bytes: 32768 },
          },
        })}
      />,
    );

    expect(
      screen.getByText("300 rows · 150 yes / 150 no · 32 KB"),
    ).toBeInTheDocument();
  });

  it("shows no stats, not zeros, for a run without them, and still offers the file", () => {
    const { container } = render(<TrainingRunDataset run={run()} />);

    expect(container.querySelectorAll("span")).toHaveLength(0);
    expect(container.textContent).not.toMatch(/\d/);
    expect(
      screen.getByRole("button", { name: "Download dataset" }),
    ).toBeInTheDocument();
  });

  it("downloads with the run's own ids", () => {
    render(<TrainingRunDataset run={run()} />);

    fireEvent.click(screen.getByRole("button", { name: "Download dataset" }));

    expect(mutate).toHaveBeenCalledWith({ modelId: "model-1", runId: "run-1" });
  });
});
