import * as React from "react";
import * as SwitchPrimitives from "@radix-ui/react-switch";
import { cva, type VariantProps } from "class-variance-authority";

import { useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import {
  newDesignSwitchThumbVariants,
  newDesignSwitchVariants,
} from "@/ui/switch-new-design";

const switchVariants = cva(
  "peer inline-flex shrink-0 cursor-pointer items-center rounded-full border-2 border-transparent transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background disabled:cursor-not-allowed disabled:opacity-50 data-[state=checked]:bg-primary data-[state=unchecked]:bg-light-slate",
  {
    variants: {
      size: {
        default: "h-6 w-11",
        sm: "h-5 w-9",
        xs: "h-4 w-7",
        "2xs": "h-3 w-5",
      },
    },
    defaultVariants: {
      size: "default",
    },
  },
);

const switchThumbVariants = cva(
  "pointer-events-none block rounded-full bg-background shadow-lg ring-0 transition-transform",
  {
    variants: {
      size: {
        default:
          "size-5 data-[state=checked]:translate-x-5 data-[state=unchecked]:translate-x-0",
        sm: "size-4 data-[state=checked]:translate-x-4 data-[state=unchecked]:translate-x-0",
        xs: "size-3 data-[state=checked]:translate-x-3 data-[state=unchecked]:translate-x-0",
        "2xs":
          "size-2 data-[state=checked]:translate-x-2 data-[state=unchecked]:translate-x-0",
      },
    },
    defaultVariants: {
      size: "default",
    },
  },
);

export interface SwitchProps
  extends
    React.ComponentPropsWithoutRef<typeof SwitchPrimitives.Root>,
    VariantProps<typeof switchVariants> {}

const Switch = React.forwardRef<
  React.ElementRef<typeof SwitchPrimitives.Root>,
  SwitchProps
>(({ className, size, ...props }, ref) => {
  const isNew = useNewDesign();

  return (
    <SwitchPrimitives.Root
      className={cn(
        isNew ? newDesignSwitchVariants() : switchVariants({ size }),
        className,
      )}
      {...props}
      ref={ref}
    >
      <SwitchPrimitives.Thumb
        className={cn(
          isNew
            ? newDesignSwitchThumbVariants()
            : switchThumbVariants({ size }),
        )}
      />
    </SwitchPrimitives.Root>
  );
});
Switch.displayName = SwitchPrimitives.Root.displayName;

export { Switch };
