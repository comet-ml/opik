import React from "react";

import { cn } from "@/lib/utils";
import { Tag } from "@/ui/tag";
import IconTag from "@/shared/IconTag/IconTag";

export const VariableHint: React.FC = () => (
  <span className="comet-body-xs text-muted-slate">
    Type{" "}
    <Tag variant="green" className="px-1 align-top font-mono">
      {"{{"}
    </Tag>{" "}
    for variables
  </span>
);

type PromptSectionHeaderProps = {
  icon: React.ComponentType<{ className?: string }>;
  iconClassName: string;
  label: string;
  end?: React.ReactNode;
  hasError?: boolean;
  className?: string;
};

const PromptSectionHeader: React.FC<PromptSectionHeaderProps> = ({
  icon,
  iconClassName,
  label,
  end,
  hasError = false,
  className,
}) => (
  <div
    className={cn(
      "comet-body-xs flex h-8 shrink-0 items-center gap-1.5 px-3 pt-1",
      className,
    )}
  >
    <IconTag icon={icon} className={iconClassName} />
    <span className={cn(hasError && "text-destructive")}>{label}</span>
    <div className="flex-1" />
    {end}
  </div>
);

export default PromptSectionHeader;
