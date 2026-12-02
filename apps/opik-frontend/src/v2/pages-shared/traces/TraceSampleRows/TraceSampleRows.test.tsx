import React from "react";
import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import TraceSampleRows from "./TraceSampleRows";

vi.mock("@/v2/pages-shared/traces/useTraceThreadPanelsState", () => ({
  default: () => ({
    handleRowClick: vi.fn(),
    activeRowId: undefined,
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
});
