import { afterEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";

import ColoredTag from "@/shared/ColoredTag/ColoredTag";
import { TooltipProvider } from "@/ui/tooltip";

const hoverTag = (labelWidth: number, tooltip?: string) => {
  vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockReturnValue(100);
  vi.spyOn(Element.prototype, "scrollWidth", "get").mockReturnValue(labelWidth);
  render(
    <TooltipProvider delayDuration={0} skipDelayDuration={0}>
      <ColoredTag label="production" tooltip={tooltip} />
    </TooltipProvider>,
  );
  fireEvent.mouseOver(screen.getByText("production"));
  fireEvent.pointerMove(screen.getByText("production"));
};

describe("ColoredTag tooltip", () => {
  afterEach(() => vi.restoreAllMocks());

  it("shows the full label when it is cut off", async () => {
    hoverTag(200);
    expect(await screen.findByRole("tooltip")).toHaveTextContent("production");
  });

  it("stays hidden when the whole label is visible", async () => {
    hoverTag(100);
    await new Promise((resolve) => setTimeout(resolve, 700));
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("always shows a tooltip of its own", async () => {
    hoverTag(100, "Added by a rule");
    expect(await screen.findByRole("tooltip")).toHaveTextContent(
      "Added by a rule",
    );
  });
});
