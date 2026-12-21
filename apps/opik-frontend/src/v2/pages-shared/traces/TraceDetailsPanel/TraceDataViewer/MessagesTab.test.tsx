import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";
import MessagesTab from "./MessagesTab";

// jsdom has no layout, so the virtualizer is driven by hand: the rows in view are the ones it renders
let rowsInView: number[] = [];
vi.mock("@tanstack/react-virtual", () => ({
  useVirtualizer: () => ({
    getVirtualItems: () =>
      rowsInView.map((index) => ({ index, key: index, start: 0 })),
    getTotalSize: () => 0,
    options: { scrollMargin: 0 },
    measureElement: () => {},
    measure: () => {},
  }),
}));

const THOUGHT = "The user greets me.";
// Enough messages for the list to virtualize
const MESSAGE_COUNT = 40;

const input = {
  messages: [
    {
      role: "assistant",
      content: [
        { type: "thinking", thinking: THOUGHT, signature: "sig" },
        { type: "text", text: "Hello!" },
      ],
    },
    ...Array.from({ length: MESSAGE_COUNT - 1 }, (_, i) => ({
      role: i % 2 === 0 ? "user" : "assistant",
      content: `Message ${i}`,
    })),
  ],
};

// Stable, as useUnifiedMedia memoizes them for the real tab
const output = {};
const media: never[] = [];

// A new element on each render, so React renders the tab again with the rows now in view
const tab = (entityId = "span-1", transformedInput: object = input) => (
  <MessagesTab
    entityId={entityId}
    transformedInput={transformedInput}
    transformedOutput={output}
    media={media}
    isLoading={false}
  />
);

const renderTab = () => {
  const result = render(tab(), { wrapper: TooltipProvider });
  return (...args: Parameters<typeof tab>) => result.rerender(tab(...args));
};

const expandAllAndOpenThinking = () => {
  // The expand-all button is labelled by a tooltip only
  fireEvent.click(
    document.querySelector(".lucide-unfold-vertical")!.closest("button")!,
  );
  fireEvent.click(screen.getByRole("button", { name: "Thinking" }));
  expect(screen.getByText(THOUGHT)).toBeVisible();
};

describe("MessagesTab thinking", () => {
  beforeEach(() => {
    localStorage.clear();
    rowsInView = [0, 1, 2];
  });

  it("keeps an opened thinking open after its row scrolls out of view and back", () => {
    const rerender = renderTab();
    expandAllAndOpenThinking();

    rowsInView = [30, 31, 32];
    rerender();
    expect(screen.queryByRole("button", { name: "Thinking" })).toBeNull();

    rowsInView = [0, 1, 2];
    rerender();

    expect(screen.getByText(THOUGHT)).toBeVisible();
  });

  it("keeps an opened thinking open when the same span's data is refreshed", () => {
    const rerender = renderTab();
    expandAllAndOpenThinking();

    rerender("span-1", structuredClone(input));

    expect(screen.getByText(THOUGHT)).toBeVisible();
  });

  it("starts the next span's thinking collapsed", () => {
    const rerender = renderTab();
    expandAllAndOpenThinking();

    rerender("span-2", structuredClone(input));

    expect(screen.getByRole("button", { name: "Thinking" })).toBeVisible();
    expect(screen.queryByText(THOUGHT)).toBeNull();
  });

  it("starts a revisited span's thinking collapsed", () => {
    const rerender = renderTab();
    expandAllAndOpenThinking();

    rerender("span-2", structuredClone(input));
    rerender("span-1", structuredClone(input));

    expect(screen.getByRole("button", { name: "Thinking" })).toBeVisible();
    expect(screen.queryByText(THOUGHT)).toBeNull();
  });

  it("keeps the messages' open and closed state when switching spans", () => {
    const rerender = renderTab();
    expandAllAndOpenThinking();
    // Rows 0-2 are assistant, user, assistant: close the user message
    fireEvent.click(screen.getByText("User"));
    expect(screen.queryByText("Message 0")).toBeNull();

    rerender("span-2", structuredClone(input));

    expect(screen.queryByText("Message 0")).toBeNull();
    expect(screen.getByText("Message 1")).toBeVisible();
  });
});
