import { fireEvent, render, screen } from "@testing-library/react";
import { ComponentProps } from "react";
import { describe, expect, it, vi } from "vitest";

import { NewDesignContext } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { Checkbox, checkboxVariants } from "@/ui/checkbox";

type CheckboxProps = ComponentProps<typeof Checkbox>;

const renderCheckbox = (props: CheckboxProps, newDesign?: boolean) => {
  const checkbox = <Checkbox {...props} />;
  render(
    newDesign === undefined ? (
      checkbox
    ) : (
      <NewDesignContext.Provider value={newDesign}>
        {checkbox}
      </NewDesignContext.Provider>
    ),
  );
  return screen.getByRole("checkbox");
};

const VARIANTS = ["default", "muted"] as const;

const OFF_BOX = [
  "data-[state=unchecked]:before:border-ds-strong",
  "data-[state=unchecked]:before:bg-ds-primary",
  "enabled:hover:data-[state=unchecked]:before:border-ds-strong-hover",
  "enabled:hover:data-[state=unchecked]:before:bg-ds-primary-hover",
  "enabled:focus-visible:data-[state=unchecked]:before:border-ds-focus",
];

const ON_BOX = [
  "before:border-transparent",
  "before:bg-ds-inverse",
  "enabled:hover:before:bg-ds-inverse/80",
  "focus-visible:before:border-ds-focus",
];

describe("Checkbox with the new design off", () => {
  it.each(VARIANTS)("keeps today's look by default (%s)", (variant) => {
    const checkbox = renderCheckbox({ variant, className: "mt-0.5" });
    expect(checkbox.className).toBe(
      cn(checkboxVariants({ variant }), "mt-0.5"),
    );
    expect(checkbox.innerHTML).toBe("");
  });

  it.each([
    [true, "lucide-check", "3"],
    ["indeterminate", "lucide-minus", "2"],
  ] as const)("keeps today's mark (%s)", (checked, icon, strokeWidth) => {
    const [indicator, ...rest] = renderCheckbox({ checked }).children;
    expect(rest).toEqual([]);
    expect(indicator.className).toBe(
      "flex items-center justify-center text-current",
    );
    expect(indicator.children).toHaveLength(1);
    expect(indicator.firstElementChild).toHaveClass(icon, "size-3");
    expect(indicator.firstElementChild).toHaveAttribute(
      "stroke-width",
      strokeWidth,
    );
  });
});

describe("Checkbox with the new design on", () => {
  it("draws a 14px box inside today's 16px button", () => {
    expect(renderCheckbox({}, true)).toHaveClass(
      "size-4",
      "before:size-3.5",
      "before:rounded-ds-2",
      "before:border",
    );
  });

  it("styles the box for every state", () => {
    expect(renderCheckbox({}, true)).toHaveClass(
      ...OFF_BOX,
      ...ON_BOX,
      "disabled:opacity-60",
    );
  });

  it.each(VARIANTS)("draws %s the same way", (variant) => {
    expect(renderCheckbox({ variant }, true)).toHaveClass(...OFF_BOX);
  });

  it.each([
    [{ checked: true }, "lucide-check"],
    [{ checked: "indeterminate" }, "lucide-minus"],
    [{ defaultChecked: true }, "lucide-check"],
  ] as const)("marks %o with %s", (props, icon) => {
    const marks = renderCheckbox(props, true).querySelectorAll("svg");
    expect(marks).toHaveLength(1);
    expect(marks[0]).toHaveClass(icon, "size-3");
  });

  it("has no mark when off", () => {
    expect(renderCheckbox({ checked: false }, true).innerHTML).toBe("");
  });

  it("lets className win and stays a peer for its label", () => {
    const checkbox = renderCheckbox({ className: "size-6 mt-0.5" }, true);
    expect(checkbox).toHaveClass("size-6", "mt-0.5", "peer");
    expect(checkbox).not.toHaveClass("size-4");
  });

  it("still reports clicks", () => {
    const onCheckedChange = vi.fn();
    fireEvent.click(renderCheckbox({ checked: false, onCheckedChange }, true));
    expect(onCheckedChange).toHaveBeenCalledExactlyOnceWith(true);
  });
});
