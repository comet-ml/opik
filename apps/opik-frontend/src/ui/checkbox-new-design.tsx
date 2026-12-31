import * as CheckboxPrimitive from "@radix-ui/react-checkbox";
import { Check, Minus } from "lucide-react";

import { cn } from "@/lib/utils";

// The box is 14px, but it is drawn inside today's 16px button. That way the
// click target and everything around it stay where they are.
export const newDesignCheckboxClasses = cn(
  "peer inline-grid size-4 shrink-0 place-items-center text-ds-on-inverse focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-60",
  "before:col-start-1 before:row-start-1 before:size-3.5 before:rounded-ds-2 before:border",
  "before:border-transparent before:bg-ds-inverse focus-visible:before:border-ds-focus enabled:hover:before:bg-ds-inverse/80",
  "data-[state=unchecked]:before:border-ds-strong data-[state=unchecked]:before:bg-ds-primary",
  "enabled:hover:data-[state=unchecked]:before:border-ds-strong-hover enabled:hover:data-[state=unchecked]:before:bg-ds-primary-hover",
  "enabled:focus-visible:data-[state=unchecked]:before:border-ds-focus",
);

export const NewDesignCheckboxMark = ({
  checked,
}: Pick<CheckboxPrimitive.CheckboxProps, "checked">) => (
  <CheckboxPrimitive.Indicator className="col-start-1 row-start-1">
    {checked === "indeterminate" ? (
      <Minus className="size-3" />
    ) : (
      <Check className="size-3" />
    )}
  </CheckboxPrimitive.Indicator>
);
