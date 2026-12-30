import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Trace } from "@/types/traces";
import TraceSampleRows from "./TraceSampleRows";

const active = vi.hoisted(() => ({ id: undefined as string | undefined }));

vi.mock("./TraceSampleRow", () => ({
  default: ({
    trace,
    summary,
    isSummaryLoading,
    onClick,
  }: {
    trace: Trace;
    summary?: string;
    isSummaryLoading?: boolean;
    onClick: (t: Trace) => void;
  }) => (
    <button
      onClick={() => onClick(trace)}
      title={summary}
      aria-busy={isSummaryLoading}
    >
      {trace.id}
    </button>
  ),
}));
vi.mock("@/v2/pages-shared/traces/useTraceThreadPanelsState", () => ({
  default: () => ({
    handleRowClick: vi.fn(),
    activeRowId: active.id,
    panels: <div data-testid="trace-panels" />,
  }),
}));

describe("TraceSampleRows", () => {
  it.each([
    ["loading", { traces: [], isPending: true }],
    ["empty", { traces: [] }],
  ])(
    "keeps the trace panels while the samples are %s, so an open trace can close",
    (_, props) => {
      render(<TraceSampleRows projectId="p1" {...props} />);
      expect(screen.getByTestId("trace-panels")).toBeInTheDocument();
    },
  );

  it("gives each row its own summary, and none to a trace without one", () => {
    render(
      <TraceSampleRows
        projectId="p1"
        traces={["t1", "t2", "t3"].map((id) => ({ id }) as Trace)}
        summaries={[
          { trace_id: "t3", summary: "Third" },
          { trace_id: "t1", summary: "First" },
        ]}
      />,
    );
    expect(
      screen.getAllByRole("button").map((row) => row.getAttribute("title")),
    ).toEqual(["First", null, "Third"]);
  });

  it.each([true, false])(
    "tells the row whether the summaries are loading: %s",
    (isSummariesLoading) => {
      render(
        <TraceSampleRows
          projectId="p1"
          traces={[{ id: "t1" } as Trace]}
          isSummariesLoading={isSummariesLoading}
        />,
      );
      expect(
        screen.getByRole("button", { busy: isSummariesLoading }),
      ).toBeInTheDocument();
    },
  );

  it("reports a row that opens, not the click that closes it", () => {
    const onRowOpen = vi.fn();
    const props = {
      traces: [{ id: "t1" } as Trace],
      projectId: "p1",
      onRowOpen,
    };
    const { rerender } = render(<TraceSampleRows {...props} />);
    fireEvent.click(screen.getByText("t1"));
    active.id = "t1";
    rerender(<TraceSampleRows {...props} traces={[...props.traces]} />);
    fireEvent.click(screen.getByText("t1"));
    expect(onRowOpen).toHaveBeenCalledTimes(1);
  });
});
