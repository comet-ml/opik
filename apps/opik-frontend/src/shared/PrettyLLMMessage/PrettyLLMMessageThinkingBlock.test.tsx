import { describe, expect, it } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";

import PrettyLLMMessageThinkingBlock from "./PrettyLLMMessageThinkingBlock";

const THOUGHT = "17*23 = 17*20 + 17*3 = 340 + 51.";

describe("PrettyLLMMessageThinkingBlock", () => {
  it("hides the thinking until its header is clicked", () => {
    render(<PrettyLLMMessageThinkingBlock text={THOUGHT} />);

    expect(screen.queryByText(THOUGHT)).not.toBeInTheDocument();

    fireEvent.click(screen.getByText("Thinking"));

    expect(screen.getByText(THOUGHT)).toBeVisible();
  });
});
