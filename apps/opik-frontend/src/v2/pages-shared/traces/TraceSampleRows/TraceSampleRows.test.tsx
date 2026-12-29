import React from "react";
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Trace } from "@/types/traces";
import TraceSampleRows from "./TraceSampleRows";

const active = vi.hoisted(() => ({ id: undefined as string | undefined }));

vi.mock("./TraceSampleRow", () => ({
  default: ({
    trace,
    onClick,
  }: {
    trace: Trace;
    onClick: (t: Trace) => void;
  }) => <button onClick={() => onClick(trace)}>{trace.id}</button>,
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
