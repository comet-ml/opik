import * as React from "react";
import TextareaAutosize, {
  TextareaAutosizeProps,
} from "react-textarea-autosize";
import { cva, type VariantProps } from "class-variance-authority";

import { useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import {
  newDesignAutoGrowVariants,
  renameFieldClasses,
} from "@/ui/field-new-design";

const autoGrowTextareaVariants = cva(
  "flex w-full resize-none overflow-hidden rounded-md bg-background text-sm text-foreground placeholder:text-light-slate focus-visible:outline-none disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray",
  {
    variants: {
      variant: {
        default:
          "border border-border invalid:border-warning hover:shadow-sm focus-visible:border-primary focus-visible:invalid:border-warning hover:disabled:shadow-none",
        ghost: "",
      },
      dimension: {
        default: "min-h-10 px-3 py-2 leading-6",
        sm: "min-h-8 px-3 py-1.5 leading-5",
      },
    },
    defaultVariants: {
      variant: "default",
      dimension: "default",
    },
  },
);

export interface AutoGrowTextareaProps
  extends
    Omit<TextareaAutosizeProps, "onChange">,
    VariantProps<typeof autoGrowTextareaVariants> {
  value: string;
  onChange?: (value: string) => void;
}

const AutoGrowTextarea = React.forwardRef<
  HTMLTextAreaElement,
  AutoGrowTextareaProps
>(({ className, variant, dimension, value, onChange, ...props }, ref) => {
  const isNew = useNewDesign();

  return (
    <TextareaAutosize
      ref={ref}
      className={cn(
        isNew
          ? newDesignAutoGrowVariants({
              variant,
              className: renameFieldClasses(className),
            })
          : autoGrowTextareaVariants({ variant, dimension, className }),
      )}
      value={value}
      onChange={(e) => onChange?.(e.target.value)}
      {...props}
    />
  );
});
AutoGrowTextarea.displayName = "AutoGrowTextarea";

export { AutoGrowTextarea };
