import { cva } from "class-variance-authority";

// The 2px padding is a transparent border, so that a caller's `border` class can
// shrink it. The focus line is an outline, because a border would be 2px thick.
export const newDesignSwitchVariants = cva(
  "peer relative inline-flex h-4 w-6 shrink-0 cursor-pointer items-center rounded-ds-full border-2 border-transparent transition-colors after:absolute after:-inset-x-0.5 after:-inset-y-1.5 focus-visible:outline focus-visible:outline-1 focus-visible:-outline-offset-1 focus-visible:outline-ds-focus disabled:cursor-not-allowed disabled:opacity-60 data-[state=checked]:bg-ds-inverse data-[state=unchecked]:bg-ds-tertiary enabled:hover:data-[state=checked]:bg-ds-inverse/80 enabled:hover:data-[state=unchecked]:bg-ds-secondary-active",
);

export const newDesignSwitchThumbVariants = cva(
  "pointer-events-none block size-3 rounded-ds-full bg-ds-primary shadow-sm transition-transform data-[state=checked]:translate-x-2 data-[state=unchecked]:translate-x-0",
);
