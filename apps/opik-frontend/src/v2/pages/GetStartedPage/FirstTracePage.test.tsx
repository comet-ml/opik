import React from "react";
import { expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import FirstTracePage from "./FirstTracePage";

vi.mock("@/v2/pages-shared/onboarding/IntegrationExplorer", () => {
  const part = (name: string) => {
    const Part = () => <div>{name}</div>;
    return Part;
  };
  const Pass = ({ children }: { children?: React.ReactNode }) => children;
  return {
    IntegrationExplorer: Object.assign(Pass, {
      FirstTrace: part("setup steps"),
      Search: part("search"),
      GetHelp: part("docs"),
      Skip: ({ onSkip }: { onSkip?: () => void }) => (
        <button onClick={onSkip}>skip</button>
      ),
      Tabs: Pass,
      Grid: ({ isFirstTraceTest }: { isFirstTraceTest?: boolean }) => (
        <div>{isFirstTraceTest ? "tools of the test" : "tools"}</div>
      ),
    }),
  };
});

it("shows the setup steps above the tools, with the status and a way out", () => {
  const onSkip = vi.fn();
  render(
    <FirstTracePage source="get-started" banner="waiting" onSkip={onSkip} />,
  );

  const steps = screen.getByText("setup steps");
  const tools = screen.getByText("tools of the test");
  expect(
    steps.compareDocumentPosition(tools) & Node.DOCUMENT_POSITION_FOLLOWING,
  ).toBeTruthy();
  expect(screen.getByText("waiting")).toBeInTheDocument();

  screen.getByRole("button", { name: "skip" }).click();
  expect(onSkip).toHaveBeenCalled();
});
