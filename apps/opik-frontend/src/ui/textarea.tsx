import * as React from "react";

import { readNewDesignSwitch, useNewDesign } from "@/contexts/new-design";
import { cn } from "@/lib/utils";
import { NEW_DESIGN_TEXTAREA, renameFieldClasses } from "@/ui/field-new-design";

const TODAY_TEXTAREA =
  "flex min-h-44 w-full rounded-md border border-input bg-background px-3 py-2 text-sm placeholder:text-light-slate invalid:border-warning hover:shadow-sm focus-visible:border-primary focus-visible:outline-none focus-visible:invalid:border-warning disabled:cursor-not-allowed disabled:bg-muted-disabled disabled:text-muted-gray disabled:placeholder:text-muted-gray hover:disabled:shadow-none";

// Read once, like the default of NewDesignContext: callers put this string on
// elements of their own, where no hook runs.
export const TEXT_AREA_CLASSES = readNewDesignSwitch()
  ? NEW_DESIGN_TEXTAREA
  : TODAY_TEXTAREA;

export interface TextareaProps extends React.TextareaHTMLAttributes<HTMLTextAreaElement> {}

const Textarea = React.forwardRef<HTMLTextAreaElement, TextareaProps>(
  ({ className, ...props }, ref) => {
    const isNew = useNewDesign();

    return (
      <textarea
        className={
          isNew
            ? cn(NEW_DESIGN_TEXTAREA, renameFieldClasses(className))
            : cn(TODAY_TEXTAREA, className)
        }
        ref={ref}
        {...props}
      />
    );
  },
);
Textarea.displayName = "Textarea";

export { Textarea };
