import React from "react";
import {
  describePriceType,
  describePriceTypeSource,
  PriceTypeTag,
} from "@/lib/model-prices";
import { TagProps } from "@/ui/tag";
import PriceFromTag from "./PriceFromTag";

const typeOf = (tag: PriceTypeTag) => {
  if (tag.kind === "catalog") return tag.type;
  return tag.kind === "alias" ? "alias" : "none";
};

type PriceTypeBadgeProps = {
  tag?: PriceTypeTag;
  size?: TagProps["size"];
};

const PriceTypeBadge: React.FC<PriceTypeBadgeProps> = ({
  tag,
  size = "sm",
}) => {
  if (!tag) return null;
  return (
    <PriceFromTag
      type={typeOf(tag)}
      label={describePriceType(tag)}
      tooltip={describePriceTypeSource(tag)}
      size={size}
      variant={tag.kind === "none" ? "default" : undefined}
      className="max-w-40 shrink-0"
    />
  );
};

export default PriceTypeBadge;
