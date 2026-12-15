import React from "react";
import { CircleDashed, RotateCcw } from "lucide-react";
import { isCatalogType } from "@/lib/model-prices";
import { Tag, TagProps } from "@/ui/tag";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { TYPE_ICON, typeTagVariantOf } from "./format";

type PriceFromTagProps = {
  type: string;
  label: string;
  tooltip?: string;
  size?: TagProps["size"];
  variant?: TagProps["variant"];
  className?: string;
};

const PriceFromTag: React.FC<PriceFromTagProps> = ({
  type,
  label,
  tooltip,
  size = "md",
  variant,
  className,
}) => {
  const Icon = isCatalogType(type) ? TYPE_ICON[type] : CircleDashed;
  const content = (
    <span className="flex min-w-0 items-center gap-1">
      <Icon className="size-3 shrink-0" />
      <span className="truncate">{label}</span>
      {type === "override" && (
        <RotateCcw className="size-3 shrink-0" aria-hidden />
      )}
    </span>
  );
  return (
    <Tag
      size={size}
      variant={variant ?? typeTagVariantOf(type)}
      className={className}
    >
      {tooltip ? (
        <TooltipWrapper content={tooltip} stopClickPropagation>
          {content}
        </TooltipWrapper>
      ) : (
        content
      )}
    </Tag>
  );
};

export default PriceFromTag;
