import React from "react";
import { Coins } from "lucide-react";
import { formatExactCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import { Skeleton } from "@/ui/skeleton";

type CostCardProps = {
  total: number;
  children?: React.ReactNode;
};

const CostCard: React.FC<CostCardProps> = ({ total, children }) => (
  <div className="flex min-h-0 flex-col">
    <div className="flex items-center gap-2 border-b px-4 py-3">
      <span className="flex size-4 shrink-0 items-center justify-center rounded bg-[var(--tag-lime-bg)]">
        <Coins className="size-2.5 text-[var(--tag-lime-text)]" />
      </span>
      <span className="comet-body-xs-accented flex-1">Estimated cost</span>
      <span className="comet-body-xs-accented tabular-nums">
        {formatExactCost(total)}
      </span>
    </div>
    <div className="comet-custom-scrollbar flex min-h-0 flex-col overflow-y-auto">
      {children}
    </div>
  </div>
);

type CostSectionProps = {
  children: React.ReactNode;
  className?: string;
};

export const CostSection: React.FC<CostSectionProps> = ({
  children,
  className,
}) => (
  <div
    className={cn(
      "flex flex-col gap-2 border-b px-4 py-3 last:border-b-0",
      className,
    )}
  >
    {children}
  </div>
);

type CostModelTitleProps = {
  model: string;
  provider?: string;
  reportedModel?: string;
};

export const CostModelTitle: React.FC<CostModelTitleProps> = ({
  model,
  provider,
  reportedModel,
}) => (
  <div className="comet-body-xs flex min-w-0 flex-col">
    <span className="flex min-w-0 items-baseline gap-2">
      <span className="truncate">{model}</span>
      {provider && (
        <span className="truncate text-muted-slate">{provider}</span>
      )}
    </span>
    {reportedModel && (
      <span className="truncate text-muted-slate">
        {`Provider answered as ${reportedModel}`}
      </span>
    )}
  </div>
);

type CostNoteProps = {
  children: React.ReactNode;
  variant?: "default" | "warning";
};

export const CostNote: React.FC<CostNoteProps> = ({
  children,
  variant = "default",
}) => (
  <p
    className={cn(
      "comet-body-xs rounded-md px-2 py-1 text-[11px]",
      variant === "warning"
        ? "bg-warning-box-bg text-warning-box-text"
        : "bg-muted text-muted-slate",
    )}
  >
    {children}
  </p>
);

export const CostLinesSkeleton: React.FC = () => (
  <div className="flex flex-col gap-2">
    <Skeleton className="h-4 w-2/3" />
    <Skeleton className="h-4 w-full" />
    <Skeleton className="h-4 w-full" />
  </div>
);

export default CostCard;
