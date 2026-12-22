import React from "react";
import { describe, it, expect } from "vitest";
import { render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import ExperimentMessagesViewer from "./ExperimentMessagesViewer";

const renderViewer = (hiddenOutputKeys?: string[]) =>
  render(
    <TooltipProvider>
      <ExperimentMessagesViewer
        input={{ messages: [{ role: "user", content: "Refund?" }] }}
        output={{ output: "Yes" }}
        hiddenOutputKeys={hiddenOutputKeys}
      />
    </TooltipProvider>,
  );

describe("ExperimentMessagesViewer hidden-fields hint", () => {
  it("names the output keys the messages view leaves out", () => {
    renderViewer(["context", "output"]);

    const hint = screen.getByText(/Also in the output, not shown here/);
    expect(hint.parentElement?.textContent).toBe(
      "Also in the output, not shown here: context, output. Use the raw view to see them.",
    );
  });

  it("shows no hint when nothing is hidden", () => {
    renderViewer([]);
    expect(screen.queryByText(/Also in the output/)).toBeNull();

    renderViewer();
    expect(screen.queryByText(/Also in the output/)).toBeNull();
  });
});
