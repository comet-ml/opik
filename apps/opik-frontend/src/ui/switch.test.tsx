import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import { Switch, SwitchProps } from "@/ui/switch";

const renderSwitch = (props: SwitchProps, newDesign = false) => {
  render(
    <NewDesignContext.Provider value={newDesign}>
      <Switch {...props} />
    </NewDesignContext.Provider>,
  );
  const track = screen.getByRole("switch");
  return { track, thumb: track.firstElementChild as HTMLElement };
};

const TODAY_TRACK =
  "peer inline-flex shrink-0 cursor-pointer items-center rounded-full border-2 border-transparent transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background disabled:cursor-not-allowed disabled:opacity-50 data-[state=checked]:bg-primary data-[state=unchecked]:bg-light-slate";
const TODAY_THUMB =
  "pointer-events-none block rounded-full bg-background shadow-lg ring-0 transition-transform";

const SIZES = [
  [undefined, "h-6 w-11", "size-5", "translate-x-5"],
  ["default", "h-6 w-11", "size-5", "translate-x-5"],
  ["sm", "h-5 w-9", "size-4", "translate-x-4"],
  ["xs", "h-4 w-7", "size-3", "translate-x-3"],
  ["2xs", "h-3 w-5", "size-2", "translate-x-2"],
] as const;

const QUEUE_DIALOG_CLASS =
  "h-[14px] w-6 border data-[state=unchecked]:bg-slate-300 [&>span]:size-3 [&>span]:data-[state=checked]:translate-x-[10px]";

describe("Switch with the new design off", () => {
  it.each(SIZES)(
    "keeps today's classes (size %s)",
    (size, trackSize, thumbSize, travel) => {
      const { track, thumb } = renderSwitch({ size, className: "ml-1" });
      expect(track.className).toBe(`${TODAY_TRACK} ${trackSize} ml-1`);
      expect(thumb.className).toBe(
        `${TODAY_THUMB} ${thumbSize} data-[state=checked]:${travel} data-[state=unchecked]:translate-x-0`,
      );
    },
  );
});

describe("Switch with the new design on", () => {
  it.each(SIZES)("draws one size (size %s)", (size) => {
    const { track, thumb } = renderSwitch({ size }, true);
    expect(track).toHaveClass("h-4", "w-6", "border-2");
    expect(thumb).toHaveClass(
      "size-3",
      "data-[state=checked]:translate-x-2",
      "data-[state=unchecked]:translate-x-0",
    );
  });

  it("uses the DS 2.0 colors", () => {
    const { track, thumb } = renderSwitch({}, true);
    expect(track).toHaveClass(
      "data-[state=unchecked]:bg-ds-tertiary",
      "data-[state=checked]:bg-ds-inverse",
      "focus-visible:outline-ds-focus",
      "disabled:opacity-60",
    );
    expect(track).not.toHaveClass("data-[state=checked]:bg-primary");
    expect(thumb).toHaveClass("bg-ds-primary");
  });

  it("changes color on hover only when enabled", () => {
    const { track } = renderSwitch({}, true);
    expect(
      Array.from(track.classList).filter((name) => name.includes("hover:")),
    ).toEqual([
      "enabled:hover:data-[state=checked]:bg-ds-inverse/80",
      "enabled:hover:data-[state=unchecked]:bg-ds-secondary-active",
    ]);
  });

  it("lets className win, as today", () => {
    const { track } = renderSwitch({ className: QUEUE_DIALOG_CLASS }, true);
    expect(track).toHaveClass(QUEUE_DIALOG_CLASS);
    expect(track).not.toHaveClass("h-4");
    expect(track).not.toHaveClass("border-2");
    expect(track).not.toHaveClass("data-[state=unchecked]:bg-ds-tertiary");
  });
});

describe.each([
  ["off", false],
  ["on", true],
])("Switch behavior with the new design %s", (_, newDesign) => {
  it("turns on and off, and tells the elements around it", () => {
    const onCheckedChange = vi.fn();
    const { track, thumb } = renderSwitch({ onCheckedChange }, newDesign);
    expect(track).toHaveClass("peer");
    expect(track).toHaveAttribute("data-state", "unchecked");

    fireEvent.click(track);
    expect(onCheckedChange).toHaveBeenLastCalledWith(true);
    expect(track).toHaveAttribute("data-state", "checked");
    expect(track).toHaveAttribute("aria-checked", "true");
    expect(thumb).toHaveAttribute("data-state", "checked");

    fireEvent.click(track);
    expect(onCheckedChange).toHaveBeenLastCalledWith(false);
  });

  it("does nothing when disabled", () => {
    const onCheckedChange = vi.fn();
    const { track } = renderSwitch(
      { disabled: true, onCheckedChange },
      newDesign,
    );
    fireEvent.click(track);
    expect(onCheckedChange).not.toHaveBeenCalled();
    expect(track).toBeDisabled();
  });
});
