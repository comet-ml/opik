import React from "react";
import { Eye, EyeOff } from "lucide-react";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";

type CodeBlockHideNullsProps = {
  hidden: boolean;
  onChange: (hidden: boolean) => void;
};

const CodeBlockHideNulls: React.FC<CodeBlockHideNullsProps> = ({
  hidden,
  onChange,
}) => {
  const label = hidden ? "Show null values" : "Hide null values";

  return (
    <TooltipWrapper content={label}>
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
  );
};

export default CodeBlockHideNulls;
