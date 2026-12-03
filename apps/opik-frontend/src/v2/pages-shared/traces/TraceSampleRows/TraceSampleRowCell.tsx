import React from "react";
import { cn } from "@/lib/utils";

type TraceSampleRowCellProps = {
  icon: React.ComponentType<{ className?: string }>;
  iconClassName?: string;
  className?: string;
  children: React.ReactNode;
};

const TraceSampleRowCell: React.FC<TraceSampleRowCellProps> = ({
  icon: Icon,
  iconClassName = "text-muted-slate",
  className,
  children,
}) => (
  <span className={cn("flex items-center gap-1 text-foreground", className)}>
    <Icon className={cn("size-3 shrink-0", iconClassName)} />
    <span className="min-w-0 truncate">{children}</span>
  </span>
);

export default TraceSampleRowCell;
