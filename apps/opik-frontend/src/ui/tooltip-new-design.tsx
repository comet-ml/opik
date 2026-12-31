import { cva } from "class-variance-authority";

// min-w-min lets content that can't wrap (a <pre>, an audio player) go past
// max-w-xs instead of being cut off. overflow-wrap:anywhere keeps one long URL
// from doing the same; break-words would not.
export const newDesignTooltipVariants = cva(
  "z-50 max-h-[calc(var(--radix-popper-available-height))] min-w-min max-w-xs overflow-hidden overflow-y-auto whitespace-pre-wrap rounded-ds-2 border border-ds-default bg-ds-subtle px-1.5 py-0.5 text-ds-body-small text-ds-primary shadow-md [overflow-wrap:anywhere]",
  {
    variants: {
      variant: {
        default: "",
        hotkey: "flex gap-1 pr-0.5",
      },
    },
  },
);
