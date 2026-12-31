import React from "react";
import { LucideIcon } from "lucide-react";

import { Card } from "@/ui/card";
import IconTag from "@/shared/IconTag/IconTag";

type RuleConfigCardProps = {
  icon: LucideIcon;
  iconClassName: string;
  title: string;
  action?: React.ReactNode;
  children: React.ReactNode;
};

export const RuleConfigCard: React.FC<RuleConfigCardProps> = ({
  icon,
  iconClassName,
  title,
  action,
  children,
}) => (
  <Card className="flex flex-col gap-1.5 bg-soft-background p-3 shadow-none">
    <div className="flex h-4 items-center gap-1.5">
      <IconTag icon={icon} className={iconClassName} />
      <h2 className="comet-body-xs-accented flex-1 text-muted-slate">
        {title}
      </h2>
      {action}
    </div>
    {children}
  </Card>
);

export const RuleConfigRows: React.FC<{ children: React.ReactNode }> = ({
  children,
}) => (
  <div className="comet-body-xs divide-y divide-border rounded-md border border-border bg-background">
    {children}
  </div>
);

type RuleConfigRowProps = {
  label: string;
  children: React.ReactNode;
};

export const RuleConfigRow: React.FC<RuleConfigRowProps> = ({
  label,
  children,
}) => (
  <div className="grid min-h-8 grid-cols-6 items-center gap-2 px-2 py-1">
    <span className="break-words">{label}</span>
    <div className="col-span-5 flex min-h-5 min-w-0 flex-wrap items-center gap-1.5 text-muted-slate">
      {children}
    </div>
  </div>
);
