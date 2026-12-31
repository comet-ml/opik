import { cva } from "class-variance-authority";

const TEXT =
  "flex w-full rounded-ds-2 text-ds-body-small text-ds-primary placeholder:text-ds-placeholder focus-visible:outline-none disabled:cursor-not-allowed disabled:text-ds-disabled disabled:placeholder:text-ds-disabled";

const BOX =
  "border border-ds-default bg-ds-primary hover:border-ds-default-hover disabled:border-ds-default disabled:bg-ds-secondary";

// "enabled:" keeps the read-only fill off a <div> that borrows TEXT_AREA_CLASSES:
// CSS counts everything you can't type in as read-only.
const TYPING =
  "focus-visible:border-ds-focus invalid:border-ds-status-error hover:invalid:border-ds-status-error focus-visible:invalid:border-ds-status-error enabled:read-only:bg-ds-subtle hover:read-only:border-ds-default focus-visible:read-only:border-ds-focus";

const BOX_PADDING = "px-1.25 py-0.75";

const FILE_BUTTON =
  "file:border-0 file:bg-transparent file:p-0 file:text-ds-primary";

export const newDesignInputVariants = cva(`${TEXT} ${FILE_BUTTON}`, {
  variants: {
    variant: { default: `${BOX} ${TYPING}`, ghost: "bg-transparent" },
    sized: { true: "h-6", false: "" },
  },
  // Chrome draws the text of an input 1px lower than the text of a button. 1px
  // less on top puts them on one line.
  compoundVariants: [
    { variant: "default", sized: true, className: "px-1.25 pb-1 pt-0.5" },
    { variant: "ghost", sized: true, className: "px-1.5 pb-1.25 pt-0.75" },
  ],
  defaultVariants: { variant: "default", sized: true },
});

export const NEW_DESIGN_TEXTAREA = `${TEXT} ${BOX} ${TYPING} ${BOX_PADDING} min-h-18 resize-none`;

export const newDesignAutoGrowVariants = cva(
  `${TEXT} min-h-6 resize-none overflow-hidden`,
  {
    variants: {
      variant: {
        default: `${BOX} ${TYPING} ${BOX_PADDING}`,
        ghost: "bg-transparent px-1.5 py-1",
      },
    },
    defaultVariants: { variant: "default" },
  },
);

// ":where" lets a caller's hover color win over the placeholder color. The padding
// on the text shows a caller's underline, which line-clamp would cut off.
export const NEW_DESIGN_SELECT_TRIGGER = `group ${TEXT} ${BOX} ${BOX_PADDING} h-6 items-center justify-between gap-2 focus:border-ds-focus focus:outline-none data-[state=open]:border-ds-focus [&:where([data-placeholder])]:text-ds-placeholder [&>span]:line-clamp-1 [&>span]:py-0.5`;

const NEW_NAMES: Record<string, string> = {
  "border-destructive": "border-ds-status-error hover:border-ds-status-error",
  "!border-destructive": "!border-ds-status-error",
  "focus-visible:border-destructive": "focus-visible:border-ds-status-error",
  "focus-visible:!border-destructive": "focus-visible:!border-ds-status-error",
  "data-[placeholder]:text-light-slate": "",
  "data-[placeholder]:dark:disabled:text-muted-gray": "",
};

// Callers write the error border and the placeholder color themselves, in today's
// colors. Left as is, hover would turn an error border gray.
export const renameFieldClasses = (className?: string) =>
  className
    ?.split(/\s+/)
    .map((name) => NEW_NAMES[name] ?? name)
    .join(" ");
