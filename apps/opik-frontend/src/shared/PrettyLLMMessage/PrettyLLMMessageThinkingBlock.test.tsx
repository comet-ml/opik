import { describe, expect, it } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { TooltipProvider } from "@/ui/tooltip";

import PrettyLLMMessageThinkingBlock from "./PrettyLLMMessageThinkingBlock";

const THOUGHT = "17*23 = 17*20 + 17*3 = 340 + 51.";
const wrapper = TooltipProvider;

describe("PrettyLLMMessageThinkingBlock", () => {
  it("hides the thinking until its header is clicked", () => {
    render(<PrettyLLMMessageThinkingBlock text={THOUGHT} />, { wrapper });

    expect(screen.queryByText(THOUGHT)).not.toBeInTheDocument();

    fireEvent.click(screen.getByText("Thinking"));

    expect(screen.getByText(THOUGHT)).toBeVisible();
  });

  it("starts collapsed again when it shows another thinking", () => {
    const { rerender } = render(
      <PrettyLLMMessageThinkingBlock text={THOUGHT} />,
      { wrapper },
    );
    fireEvent.click(screen.getByText("Thinking"));

    rerender(<PrettyLLMMessageThinkingBlock text="Another thought." />);

    expect(screen.queryByText("Another thought.")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Thinking" })).toHaveAttribute(
      "aria-expanded",
      "false",
    );
  });

  it("toggles from a focusable button that reports whether it is open", () => {
    render(<PrettyLLMMessageThinkingBlock text={THOUGHT} />, { wrapper });
    const toggle = screen.getByRole("button", { name: "Thinking" });

    toggle.focus();

    expect(toggle).toHaveFocus();
    expect(toggle).toHaveAttribute("aria-expanded", "false");
    fireEvent.click(toggle);
    expect(toggle).toHaveAttribute("aria-expanded", "true");
  });

  it("offers to copy the thinking once open", () => {
    render(<PrettyLLMMessageThinkingBlock text={THOUGHT} />, { wrapper });

    fireEvent.click(screen.getByRole("button", { name: "Thinking" }));

    expect(screen.getAllByRole("button")).toHaveLength(2);
  });

  it("shows redacted thinking under its own label, with nothing to copy", () => {
    render(
      <PrettyLLMMessageThinkingBlock
        text="Encrypted."
        label="Thinking (redacted)"
        redacted
      />,
      { wrapper },
    );

    fireEvent.click(
      screen.getByRole("button", { name: "Thinking (redacted)" }),
    );

    expect(screen.getByText("Encrypted.")).toBeVisible();
    expect(screen.getAllByRole("button")).toHaveLength(1);
  });

  it("follows the open state it is given", () => {
    const { rerender } = render(
      <PrettyLLMMessageThinkingBlock text={THOUGHT} open />,
      { wrapper },
    );

    expect(screen.getByText(THOUGHT)).toBeVisible();

    rerender(<PrettyLLMMessageThinkingBlock text={THOUGHT} open={false} />);

    expect(screen.queryByText(THOUGHT)).not.toBeInTheDocument();
  });
});
