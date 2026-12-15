import {
  CatalogType,
  canonicalPrice,
  isCatalogType,
  isDecimal,
} from "@/lib/model-prices";
import {
  Building2,
  CircleDashed,
  Link2,
  LucideIcon,
  PackagePlus,
} from "lucide-react";
import { TagProps } from "@/ui/tag";

export const PRICE_UNIT_SUFFIX = "/1M tok";

export const formatTokens = (tokens: number) => tokens.toLocaleString("en-US");

export const formatPrice = (perMillion?: string) => {
  if (!perMillion) {
    return undefined;
  }
  const value = Number(perMillion);
  // Up to 4 decimals, so a cache write at $3.375 isn't shown as $3.38 and a
  // cost card's tokens × rate can be checked by hand.
  if (value === 0 || value >= 0.001) {
    return `$${value.toLocaleString("en-US", {
      minimumFractionDigits: value >= 1 ? 2 : 3,
      maximumFractionDigits: 4,
    })}`;
  }
  return `$${value.toLocaleString("en-US", { maximumSignificantDigits: 2 })}`;
};

// A custom rate as the organization entered it, since formatPrice rounds and amount × rate should multiply out by hand.
export const formatExactPrice = (rate: string) => {
  const canonical = canonicalPrice(rate);
  if (!isDecimal(canonical)) return formatPrice(rate) ?? "$0";
  const [integer, fraction] = canonical.split(".");
  return `$${Number(integer).toLocaleString("en-US")}${
    fraction ? `.${fraction}` : ""
  }`;
};

export const TYPE_TAG_VARIANT: Record<CatalogType, TagProps["variant"]> = {
  default: "gray",
  override: "yellow",
  custom: "green",
  alias: "blue",
};

export const formatShare = (share: number) => {
  if (!Number.isFinite(share) || share <= 0) return "";
  return share < 0.01 ? "<1%" : `${Math.round(share * 100)}%`;
};

export const TYPE_ICON: Record<CatalogType, LucideIcon> = {
  default: CircleDashed,
  override: Building2,
  custom: PackagePlus,
  alias: Link2,
};

export const typeTagVariantOf = (type: string): TagProps["variant"] =>
  isCatalogType(type) ? TYPE_TAG_VARIANT[type] : TYPE_TAG_VARIANT.default;
