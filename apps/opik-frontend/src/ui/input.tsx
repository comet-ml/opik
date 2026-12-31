import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";

import { useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import {
  newDesignInputVariants,
  renameFieldClasses,
} from "@/ui/field-new-design";

const STYLED_BASE =
  "flex w-full rounded-md bg-background text-sm text-foreground file:border-0 file:bg-transparent file:text-sm file:font-medium placeholder:text-light-slate focus-visible:outline-none disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray";

const inputVariants = cva("", {
  variants: {
    variant: {
      default: `${STYLED_BASE} border border-border invalid:border-warning hover:shadow-sm focus-visible:border-primary focus-visible:invalid:border-warning hover:disabled:shadow-none`,
      ghost: STYLED_BASE,
      unstyled: "",
    },
    dimension: {
      default: "h-10 px-3 py-2",
      sm: "h-8 px-3 pb-1.5 pt-1",
      xs: "h-6 px-3 py-1 text-xs",
      none: "",
    },
  },
  defaultVariants: {
    variant: "default",
    dimension: "default",
  },
});

export interface InputProps
  extends
    React.InputHTMLAttributes<HTMLInputElement>,
    VariantProps<typeof inputVariants> {}

const Input = React.forwardRef<HTMLInputElement, InputProps>(
  ({ className, variant, dimension, type, ...props }, ref) => {
    const isNew = useNewDesign() && variant !== "unstyled";

    return (
      <input
        type={type}
        className={cn(
          isNew
            ? newDesignInputVariants({
                variant,
                sized: dimension !== "none",
                className: renameFieldClasses(className),
              })
            : inputVariants({ variant, dimension, className }),
        )}
        ref={ref}
        {...props}
      />
    );
  },
);
Input.displayName = "Input";

export { Input };
