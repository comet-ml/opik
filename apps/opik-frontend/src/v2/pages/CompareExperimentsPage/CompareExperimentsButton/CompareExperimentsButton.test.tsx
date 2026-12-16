import { describe, it, expect, vi, beforeEach } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { TooltipProvider } from "@/ui/tooltip";
import { Experiment } from "@/types/datasets";
import CompareExperimentsButton from "./CompareExperimentsButton";

const mockNavigate = vi.fn();
vi.mock("@tanstack/react-router", () => ({
  useNavigate: () => mockNavigate,
}));

vi.mock(
  "@/v2/pages/CompareExperimentsPage/useDatasetIdFromCompareExperimentsURL",
  () => ({
    useDatasetIdFromCompareExperimentsURL: () => "dataset-1",
  }),
);

vi.mock("@/store/AppStore", () => ({
  default: vi.fn((selector) =>
    selector({
      activeWorkspaceName: "test-workspace",
    }),
  ),
  useActiveProjectId: () => "test-project-id",
}));

const buildExperiment = (id: string) =>
  ({
    id,
    name: `Experiment ${id}`,
    dataset_id: "dataset-1",
    created_at: "2026-09-01T00:00:00Z",
  }) as Experiment;

const mockUseExperimentsList = vi.fn();
vi.mock("@/api/datasets/useExperimentsList", () => ({
  default: (...args: unknown[]) => mockUseExperimentsList(...args),
}));

describe("CompareExperimentsButton", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.history.replaceState(null, "", "/");
    mockUseExperimentsList.mockReturnValue({
      data: {
        content: [
          buildExperiment("exp-1"),
          buildExperiment("exp-2"),
          buildExperiment("exp-3"),
        ],
        total: 3,
      },
      isPending: false,
    });
  });

  it("clears stale pair ids when replacing a candidate", () => {
    window.history.replaceState(
      null,
      "",
      `/?${new URLSearchParams({
        experiments: JSON.stringify(["exp-1", "exp-2"]),
        baseline: "exp-1",
        candidate: "exp-2",
        pairView: "new_failures",
      })}`,
    );

    render(
      <TooltipProvider>
        <QueryParamProvider adapter={WindowHistoryAdapter}>
          <CompareExperimentsButton />
        </QueryParamProvider>
      </TooltipProvider>,
    );

    fireEvent.click(screen.getByRole("button", { name: "Compare" }));
    fireEvent.click(screen.getByText("Experiment exp-2"));
    fireEvent.click(screen.getByText("Experiment exp-3"));
    fireEvent.click(
      screen.getByRole("button", { name: "Compare 2 experiments" }),
    );

    expect(mockUseExperimentsList).toHaveBeenLastCalledWith(
      expect.objectContaining({
        filters: [expect.objectContaining({ value: "dataset-1" })],
      }),
      expect.anything(),
    );
    const query = new URLSearchParams(window.location.search);
    expect(JSON.parse(query.get("experiments") ?? "null")).toEqual([
      "exp-1",
      "exp-3",
    ]);
    expect(query.get("baseline")).toBeNull();
    expect(query.get("candidate")).toBeNull();
    expect(query.get("pairView")).toBe("new_failures");
    expect(mockNavigate).not.toHaveBeenCalled();
  });
});
