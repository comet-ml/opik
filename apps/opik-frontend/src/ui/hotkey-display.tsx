import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";

import { useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { newDesignHotkeyClass } from "@/ui/hotkey-display-new-design";

const hotkeyDisplayVariants = cva(
  "inline-flex items-center justify-center rounded-md opacity-90",
  {
    variants: {
      variant: {
        default: "bg-white/20 dark:bg-white/25",
        outline:
          "border border-input bg-background text-muted-foreground dark:border-border dark:bg-input dark:text-foreground-secondary dark:group-disabled:text-muted-gray",
      },
      size: {
        default: "h-8 min-w-8 px-2",
        "2xs": "h-[16px] min-w-4 rounded px-[2px] text-xs",
        xs: "h-[18px] min-w-4 rounded px-[3px] text-xs",
        sm: "h-6 min-w-6 rounded-md px-1.5",
        lg: "h-10 min-w-10 rounded-md px-3",
      },
    },
    defaultVariants: {
      variant: "default",
      size: "sm",
    },
  },
);

export interface HotkeyDisplayProps
  extends
    React.HTMLAttributes<HTMLSpanElement>,
    VariantProps<typeof hotkeyDisplayVariants> {
  hotkey: React.ReactNode;
}

const HotkeyDisplay = React.forwardRef<HTMLSpanElement, HotkeyDisplayProps>(
  ({ className, variant, size, hotkey, ...props }, ref) => {
    const isNewDesign = useNewDesign();

    return (
      <span
        className={cn(
          isNewDesign
            ? newDesignHotkeyClass
            : hotkeyDisplayVariants({ variant, size }),
          className,
        )}
        ref={ref}
        {...props}
      >
        {hotkey}
      </span>
    );
  },
);
HotkeyDisplay.displayName = "HotkeyDisplay";

export { HotkeyDisplay, hotkeyDisplayVariants };
