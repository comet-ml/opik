import * as React from "react";
import { Slot } from "@radix-ui/react-slot";
import { cva, type VariantProps } from "class-variance-authority";

import { useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { newDesignButtonVariants, padButtonText } from "@/ui/button-new-design";

const buttonVariants = cva(
  "comet-body-s-accented group inline-flex items-center justify-center whitespace-nowrap rounded-md transition-colors focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-ring disabled:pointer-events-none disabled:opacity-50",
  {
    variants: {
      variant: {
        default:
          "bg-primary text-primary-foreground hover:bg-primary-hover active:bg-primary-active disabled:bg-muted-gray disabled:opacity-100 dark:text-foreground dark:disabled:bg-muted-disabled dark:disabled:text-muted-gray",
        special:
          "bg-[var(--special-button)] text-primary-foreground hover:bg-[var(--special-button-hover)] active:bg-[var(--special-button-active)] disabled:bg-muted-gray disabled:opacity-100 dark:text-foreground dark:disabled:text-muted-disabled",
        destructive:
          "border border-destructive bg-background text-destructive hover:bg-destructive/5 active:bg-destructive/10 disabled:border-muted-gray disabled:text-muted-gray disabled:opacity-100",
        outline:
          "border border-border bg-background hover:bg-primary-foreground hover:text-foreground active:bg-primary-100 active:text-foreground disabled:border-muted-disabled disabled:text-muted-gray disabled:opacity-100",
        secondary:
          "bg-primary-100 text-primary hover:bg-secondary hover:text-primary-hover active:bg-secondary active:text-primary-active disabled:bg-muted-disabled disabled:text-muted-gray disabled:opacity-100 dark:bg-input dark:text-foreground hover:dark:bg-primary-100 dark:disabled:text-muted-gray",
        ghost:
          "font-normal hover:text-primary-hover active:text-primary-active disabled:text-muted-gray disabled:opacity-100",
        // Disabled fades via opacity: Tailwind's `white` is a CSS var, so
        // modifiers like disabled:text-white/40 don't generate any style.
        ghostInverted:
          "text-white/80 hover:bg-white/10 active:bg-white/15 font-normal hover:text-white active:text-white disabled:opacity-40",
        minimal:
          "font-normal text-light-slate hover:text-foreground active:text-foreground disabled:text-muted-gray disabled:opacity-100",
        link: "text-primary underline-offset-4 hover:underline dark:text-primary-hover dark:disabled:text-muted-gray",
        tableLink:
          "text-foreground underline underline-offset-4 hover:text-primary active:text-primary-active disabled:text-muted-gray disabled:opacity-100 dark:hover:text-primary-hover",
      },
      size: {
        default: "h-10 px-4 py-2",
        sm: "h-8 px-3",
        xs: "h-7 px-2.5",
        "2xs": "h-6 px-2 text-xs",
        "3xs": "h-4 px-1 text-xs",
        lg: "h-11 px-8",
        icon: "size-10 [&>svg]:size-4 [&>svg]:shrink-0",
        "icon-sm": "size-8 [&>svg]:size-3.5 [&>svg]:shrink-0",
        "icon-lg": "size-11 [&>svg]:size-4 [&>svg]:shrink-0",
        "icon-xs": "size-7 [&>svg]:size-3.5 [&>svg]:shrink-0",
        "icon-2xs": "size-6 [&>svg]:size-3 [&>svg]:shrink-0",
        "icon-3xs": "size-4 [&>svg]:size-3 [&>svg]:shrink-0",
        "icon-4xs": "size-3.5 rounded [&>svg]:size-2.5 [&>svg]:shrink-0",
      },
    },
    defaultVariants: {
      variant: "default",
      size: "default",
    },
  },
);

type OldVariants = VariantProps<typeof buttonVariants>;
type NewVariants = VariantProps<typeof newDesignButtonVariants>;

// null keeps today's look: design will redraw the dark selection bars.
const NEW_LOOK: Record<
  NonNullable<OldVariants["variant"]>,
  NewVariants["look"]
> = {
  default: "default",
  special: "default",
  destructive: "outline",
  outline: "outline",
  secondary: "outline",
  ghost: "ghost",
  ghostInverted: null,
  minimal: "ghost",
  link: "link",
  tableLink: "link",
};

const NEW_SIZE: Record<
  NonNullable<OldVariants["size"]>,
  NewVariants["size"]
> = {
  default: "text",
  sm: "text",
  xs: "text",
  "2xs": "text",
  "3xs": "smallText",
  lg: "text",
  icon: "icon",
  "icon-sm": "icon",
  "icon-lg": "icon",
  "icon-xs": "icon",
  "icon-2xs": "icon",
  "icon-3xs": "smallIcon",
  "icon-4xs": "smallIcon",
};

export interface ButtonProps
  extends
    React.ButtonHTMLAttributes<HTMLButtonElement>,
    VariantProps<typeof buttonVariants> {
  asChild?: boolean;
  badge?: boolean;
  destructive?: boolean;
}

const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  (
    {
      className,
      variant,
      size,
      asChild = false,
      badge = false,
      destructive = false,
      children,
      ...props
    },
    ref,
  ) => {
    const Comp = asChild ? Slot : "button";
    const newLook = NEW_LOOK[variant ?? "default"];
    const isNew = useNewDesign() && Boolean(newLook);

    return (
      <Comp
        className={cn(
          badge && "comet-button-badge",
          isNew
            ? newDesignButtonVariants({
                look: newLook,
                size: NEW_SIZE[size ?? "default"],
                destructive: destructive || variant === "destructive",
              })
            : buttonVariants({
                variant: destructive ? "destructive" : variant,
                size,
              }),
          className,
        )}
        ref={ref}
        {...props}
      >
        {isNew ? padButtonText(children, asChild) : children}
      </Comp>
    );
  },
);
Button.displayName = "Button";

export { Button, buttonVariants };
