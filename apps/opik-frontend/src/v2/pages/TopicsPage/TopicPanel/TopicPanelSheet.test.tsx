import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { QueryParamProvider } from "use-query-params";
import { WindowHistoryAdapter } from "use-query-params/adapters/window";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import TopicPanelSheet from "./TopicPanelSheet";

const TOPICS = [
  makeTopic({ id: "a", rank: 1 }),
  makeTopic({ id: "b", rank: 2 }),
  makeTopic({ id: "c", rank: 3 }),
];

const renderSheet = (topic = TOPICS[1]) => {
  const onSelect = vi.fn();
  const onClose = vi.fn();
  render(
    <QueryParamProvider adapter={WindowHistoryAdapter}>
      <TopicPanelSheet
        topics={TOPICS}
        topic={topic}
        onSelect={onSelect}
        onClose={onClose}
        renderPanel={(shown) => <div data-testid="panel">{shown.id}</div>}
      />
    </QueryParamProvider>,
  );
  return { onSelect, onClose };
};

const button = (name: RegExp) => screen.getByRole("button", { name });

describe("TopicPanelSheet", () => {
  beforeEach(() => window.history.replaceState(null, "", "/"));

  it("moves focus into the drawer when it opens", () => {
    renderSheet();
    expect(screen.getByRole("dialog")).toHaveFocus();
  });

  it("moves with J and K", () => {
    const { onSelect } = renderSheet();
    fireEvent.keyDown(document, { key: "j" });
    expect(onSelect).toHaveBeenLastCalledWith("a");
    fireEvent.keyDown(document, { key: "k" });
    expect(onSelect).toHaveBeenLastCalledWith("c");
  });

  it("leaves Esc and J/K to an open sample trace", () => {
    window.history.replaceState(null, "", "/?trace=t1");
    const { onSelect, onClose } = renderSheet();
    fireEvent.keyDown(document, { key: "Escape" });
    fireEvent.keyDown(document, { key: "j" });
    expect(onClose).not.toHaveBeenCalled();
    expect(onSelect).not.toHaveBeenCalled();
  });

  it("closes with Esc when no trace is open", () => {
    const { onClose } = renderSheet();
    fireEvent.keyDown(document, { key: "Escape" });
    expect(onClose).toHaveBeenCalled();
  });

  it.each([
    ["first", TOPICS[0], /Previous/],
    ["last", TOPICS[2], /Next/],
  ])("has nowhere to go past the %s topic", (_, topic, name) => {
    renderSheet(topic);
    expect(button(name)).toBeDisabled();
  });
});
