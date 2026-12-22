import React from "react";
import { Eye, EyeOff } from "lucide-react";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";

type CodeBlockHideNullsProps = {
  hidden: boolean;
  /** How many null keys are hidden right now: 0 while they are shown. */
  hiddenCount: number;
  isSearching: boolean;
  onChange: (hidden: boolean) => void;
};

const CodeBlockHideNulls: React.FC<CodeBlockHideNullsProps> = ({
  hidden,
  hiddenCount,
  isSearching,
  onChange,
}) => {
  const label = hidden ? "Show null values" : "Hide null values";
  const tooltip =
    hidden && isSearching ? "Null values are shown while searching" : label;

  return (
    <div className="flex shrink-0 items-center gap-1">
      <TooltipWrapper content={tooltip}>
        <button
          type="button"
          onClick={() => onChange(!hidden)}
          aria-label={label}
          aria-pressed={hidden}
          className="flex size-3.5 shrink-0 items-center justify-center text-muted-slate transition-colors hover:text-foreground"
        >
          {hidden ? (
            <EyeOff className="size-2.5" />
          ) : (
            <Eye className="size-2.5" />
          )}
        </button>
      </TooltipWrapper>
      {hiddenCount > 0 && (
        <span className="comet-body-xs whitespace-nowrap text-light-slate">
          {hiddenCount} {hiddenCount === 1 ? "null" : "nulls"} hidden
        </span>
      )}
    </div>
  );
};

export default CodeBlockHideNulls;
