import React from "react";
import { TriangleAlert } from "lucide-react";

import { cn } from "@/lib/utils";

type WarningCalloutProps = {
  className?: string;
  children: React.ReactNode;
};

/** The warning box the guardrails panels put beside a field: an icon and a short reason. */
const WarningCallout: React.FC<WarningCalloutProps> = ({
  className,
  children,
}) => (
  <div
    className={cn(
      "comet-body-xs flex items-start gap-2 rounded-md bg-warning-box-bg p-2 text-warning-box-text",
      className,
    )}
  >
    <TriangleAlert className="mt-0.5 size-3.5 shrink-0 text-warning-box-icon-text" />
    <span>{children}</span>
  </div>
);

export default WarningCallout;
