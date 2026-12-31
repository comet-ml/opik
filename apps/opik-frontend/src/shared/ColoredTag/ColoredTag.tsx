import React, { useMemo, useRef, useState } from "react";

import { Tag, TagProps } from "@/ui/tag";
import { generateTagVariant } from "@/lib/traces";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";

export interface ColoredTagProps {
  label: string;
  tooltip?: string | React.ReactElement | null;
  size?: TagProps["size"];
  variant?: TagProps["variant"];
  testId?: string;
  className?: string;
  IconComponent?: React.ComponentType<{ className?: string }>;
}

const ColoredTag: React.FunctionComponent<ColoredTagProps> = ({
  label,
  tooltip,
  size = "md",
  variant: variantOverride,
  testId,
  className,
  IconComponent,
}) => {
  const hashedVariant = useMemo(() => generateTagVariant(label), [label]);
  const variant = variantOverride ?? hashedVariant;

  const labelRef = useRef<HTMLSpanElement>(null);
  const [isTruncated, setIsTruncated] = useState(false);

  const checkTruncation = () => {
    const el = labelRef.current;
    if (el) {
      setIsTruncated(el.scrollWidth > el.clientWidth);
    }
  };

  return (
    <Tag
      size={size}
      variant={variant}
      data-testid={testId}
      className={className}
    >
      <TooltipWrapper
        content={tooltip ?? (isTruncated ? label : null)}
        stopClickPropagation
      >
        <div
          className="flex min-w-0 items-center gap-1"
          onMouseEnter={checkTruncation}
        >
          {IconComponent && <IconComponent className="size-3 shrink-0" />}
          <span ref={labelRef} className="truncate">
            {label}
          </span>
        </div>
      </TooltipWrapper>
    </Tag>
  );
};

export default ColoredTag;
