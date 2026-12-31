import * as React from "react";
import * as TooltipPrimitive from "@radix-ui/react-tooltip";
import { cva, type VariantProps } from "class-variance-authority";

import { useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { usePortalContainer } from "@/lib/portal-container";
import { newDesignTooltipVariants } from "@/ui/tooltip-new-design";

const TooltipProvider = TooltipPrimitive.Provider;

const Tooltip = TooltipPrimitive.Root;

const TooltipTrigger = TooltipPrimitive.Trigger;

const TooltipPortal: React.FC<
  React.ComponentPropsWithoutRef<typeof TooltipPrimitive.Portal>
> = ({ children, ...props }) => {
  const container = usePortalContainer();
  return (
    <TooltipPrimitive.Portal container={container} {...props}>
      {children}
    </TooltipPrimitive.Portal>
  );
};

const TooltipArrow = React.forwardRef<
  React.ElementRef<typeof TooltipPrimitive.Arrow>,
  React.ComponentPropsWithoutRef<typeof TooltipPrimitive.Arrow>
>(({ className, ...props }, ref) => (
  <TooltipPrimitive.Arrow
    ref={ref}
    className={cn("fill-tooltip", className)}
    {...props}
  />
));

TooltipArrow.displayName = TooltipPrimitive.Arrow.displayName;

export const tooltipVariants = cva(
  "comet-body-s z-50 max-h-[calc(var(--radix-popper-available-height))] max-w-[50vw] overflow-hidden overflow-y-auto whitespace-pre-wrap rounded-md border bg-tooltip text-tooltip-foreground shadow-md data-[side=bottom]:slide-in-from-top-2 data-[side=left]:slide-in-from-right-2 data-[side=right]:slide-in-from-left-2 data-[side=top]:slide-in-from-bottom-2",
  {
    variants: {
      variant: {
        default:
          "comet-body-xs border border-border bg-soft-background p-2 text-foreground-secondary",
        hotkey: "flex py-1.5 pl-3 pr-2",
      },
    },
    defaultVariants: {
      variant: "default",
    },
  },
);

export interface TooltipContentProps
  extends
    React.ComponentPropsWithoutRef<typeof TooltipPrimitive.Content>,
    VariantProps<typeof tooltipVariants> {
  asChild?: boolean;
}

const TooltipContent = React.forwardRef<
  React.ElementRef<typeof TooltipPrimitive.Content>,
  TooltipContentProps
>(({ className, variant, sideOffset = 4, ...props }, ref) => {
  const container = usePortalContainer();
  const variants = useNewDesign() ? newDesignTooltipVariants : tooltipVariants;
  return (
    <TooltipPrimitive.Content
      ref={ref}
      sideOffset={sideOffset}
      collisionBoundary={container ?? undefined}
      className={cn(variants({ variant, className }))}
      {...props}
    />
  );
});
TooltipContent.displayName = TooltipPrimitive.Content.displayName;

export {
  Tooltip,
  TooltipArrow,
  TooltipTrigger,
  TooltipContent,
  TooltipProvider,
  TooltipPortal,
};
