import React from "react";
import { describe, it, expect, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import { ExperimentItem } from "@/types/datasets";
import ExperimentItemContent from "./ExperimentItemContent";

vi.mock("@tanstack/react-router", () => ({
  Link: ({ children }: { children: React.ReactNode }) => <>{children}</>,
  useLocation: () => ({ href: "/" }),
}));

vi.mock("@/ui/resizable", () => ({
  ResizablePanelGroup: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
  ResizablePanel: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
  ResizableHandle: () => null,
}));

vi.mock("@/api/attachments/useAttachmentsList", () => ({
  default: () => ({ data: undefined, isLoading: false }),
}));

vi.mock("@/lib/media", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/media")>()),
  detectAdditionalMedia: (_: unknown, existing: unknown) =>
    Promise.resolve(existing),
}));

vi.mock(
  "@/v2/pages-shared/experiments/ExperimentMessagesViewer/ExperimentMessagesViewer",
  () => ({
    default: ({
      input,
      output,
      actions,
      hiddenOutputKeys,
    }: {
      input: unknown;
      output: unknown;
      actions: React.ReactNode;
      hiddenOutputKeys?: string[];
    }) => (
      <div>
        {actions}
        <pre data-testid="messages">{JSON.stringify({ input, output })}</pre>
        <pre data-testid="hidden-keys">{JSON.stringify(hiddenOutputKeys)}</pre>
      </div>
    ),
  }),
);

vi.mock("@/shared/CopyButton/CopyButton", () => ({
  default: ({ text }: { text: string }) => (
    <pre data-testid="copy-text">{text}</pre>
  ),
}));

vi.mock("@/shared/SyntaxHighlighter/SyntaxHighlighter", () => ({
  default: ({ data }: { data: unknown }) => (
    <pre data-testid="raw">{JSON.stringify(data)}</pre>
  ),
}));

const COMPLETION = {
  id: "chatcmpl-1",
  model: "gpt-4o",
  choices: [
    {
      index: 0,
      message: { role: "assistant", content: "Yes" },
      finish_reason: "stop",
    },
  ],
};

const INPUT = { messages: [{ role: "user", content: "Refund?" }] };

const buildItem = (output: object): ExperimentItem =>
  ({
    id: "item-1",
    experiment_id: "exp-1",
    dataset_item_id: "ds-item-1",
    trace_id: "trace-1",
    input: { question: "Refund?" },
    output,
  }) as ExperimentItem;

const renderContent = (output: object) =>
  render(
    <TooltipProvider>
      <ExperimentItemContent
        experimentItems={[buildItem(output)]}
        experimentsIds={["exp-1"]}
        openTrace={vi.fn()}
      />
    </TooltipProvider>,
  );

describe("ExperimentItemContent run output", () => {
  it("renders a wrapped LLM conversation as messages without the wrapper's extra keys", () => {
    renderContent({ input: INPUT, output: COMPLETION });

    expect(
      JSON.parse(screen.getByTestId("messages").textContent ?? ""),
    ).toEqual({ input: INPUT, output: COMPLETION });
    expect(screen.queryByTestId("raw")).toBeNull();
  });

  it("switches to the full raw output and back", () => {
    renderContent({ input: INPUT, output: COMPLETION });

    fireEvent.click(screen.getByRole("button", { name: "Show raw output" }));
    expect(JSON.parse(screen.getByTestId("raw").textContent ?? "")).toEqual({
      input: INPUT,
      output: COMPLETION,
    });
    expect(screen.queryByTestId("messages")).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "Show as messages" }));
    expect(screen.getByTestId("messages")).toBeTruthy();
  });

  it("copies only the task's output, not the wrapper's task input", () => {
    renderContent({ input: INPUT, output: COMPLETION });

    expect(
      JSON.parse(screen.getByTestId("copy-text").textContent ?? ""),
    ).toEqual(COMPLETION);
  });

  it("passes the output keys the messages view does not render", () => {
    renderContent({
      input: INPUT,
      output: { ...COMPLETION, context: ["doc-1"] },
    });

    expect(
      JSON.parse(screen.getByTestId("hidden-keys").textContent ?? ""),
    ).toEqual(["context"]);
  });

  it("keeps the JSON viewer when the wrapped output is not a conversation", () => {
    renderContent({ input: INPUT, output: { answer: "Yes", score: 1 } });

    expect(screen.getByTestId("raw")).toBeTruthy();
    expect(screen.queryByTestId("messages")).toBeNull();
  });

  it("keeps the JSON viewer when the output is not wrapped", () => {
    renderContent(COMPLETION);

    expect(screen.getByTestId("raw")).toBeTruthy();
    expect(screen.queryByTestId("messages")).toBeNull();
  });
});
