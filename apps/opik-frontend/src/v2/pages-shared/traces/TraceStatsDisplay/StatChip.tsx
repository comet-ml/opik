import React from "react";

import { Tag, TagProps } from "@/ui/tag";
import { cn } from "@/lib/utils";

const StatChip = React.forwardRef<HTMLDivElement, TagProps>(
  ({ className, ...props }, ref) => (
    <Tag
      ref={ref}
      size="lg"
      className={cn(
        "flex max-w-full items-center gap-1.5 px-2 text-foreground",
        className,
      )}
      {...props}
    />
  ),
);
StatChip.displayName = "StatChip";

export default StatChip;
