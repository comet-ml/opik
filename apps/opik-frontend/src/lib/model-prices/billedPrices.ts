import type { ModelPriceResolution } from "./types";
import {
  CostOrigin,
  CostedSpan,
  GroupBreakdown,
  ModelCostGroup,
  SpanBreakdown,
  billedCostOf,
  costsMatch,
  parseCostVersion,
  priceGroup,
  priceSpan,
} from "./costBreakdown";

export type BilledCheck = "billed" | "built_in_changed" | "today";

export interface BilledSpanPrices {
  resolution: ModelPriceResolution;
  breakdown: SpanBreakdown;
  check: BilledCheck;
}

export interface BilledGroupPrices {
  resolution: ModelPriceResolution;
  breakdown: GroupBreakdown;
  check: BilledCheck;
}

// Built-in prices have no history, so a span priced by them is resolved without the organization's rows.
export const billedListVersionOf = (origin: CostOrigin): number | undefined => {
  if (origin.kind === "organization") return origin.listVersion;
  if (origin.kind === "built_in" || origin.kind === "load_failed") return 0;
  return undefined;
};

export const sharedCostVersionOf = (spans: CostedSpan[]) => {
  const versions = new Set(
    spans.map((span) => span.total_estimated_cost_version?.trim() ?? ""),
  );
  return versions.size === 1 ? Array.from(versions)[0] : undefined;
};

// A stamp names the price list, or the built-in price files, a span was billed with. A built-in table that changed
// since, or a span whose organization prices failed to load, has no stamp to match, so the cost decides: today's
// built-in rates that still give the billed cost are the ones it paid.
const checkOf = (
  version: string | null | undefined,
  billed: ModelPriceResolution,
  addsUp: boolean,
): BilledCheck => {
  const stamp = version?.trim();
  const origin = parseCostVersion(stamp);
  if (origin.kind === "organization") {
    return billed.cost_version === stamp ? "billed" : "today";
  }
  if (origin.kind === "built_in" || origin.kind === "load_failed") {
    return billed.cost_version === stamp || addsUp
      ? "billed"
      : "built_in_changed";
  }
  return "today";
};

export const priceBilledSpan = (
  span: CostedSpan,
  today: ModelPriceResolution,
  billed?: ModelPriceResolution,
): BilledSpanPrices => {
  const current = priceSpan(span, today);
  if (!billed) return { resolution: today, breakdown: current, check: "today" };
  const check = checkOf(
    span.total_estimated_cost_version,
    billed,
    costsMatch(billedCostOf(span), Number(billed.cost) || 0),
  );
  if (check !== "billed")
    return { resolution: today, breakdown: current, check };
  return {
    resolution: billed,
    breakdown: {
      ...priceSpan(span, billed),
      today: current.today,
      freshness: current.freshness,
    },
    check,
  };
};

export interface GroupSpanResolutions {
  today?: (ModelPriceResolution | undefined)[];
  billed?: (ModelPriceResolution | undefined)[];
}

export const priceBilledGroup = (
  group: ModelCostGroup,
  today: ModelPriceResolution,
  billed?: ModelPriceResolution,
  spanResolutions: GroupSpanResolutions = {},
): BilledGroupPrices => {
  const current = priceGroup(group, today, spanResolutions.today);
  const version = sharedCostVersionOf(group.spans);
  if (!billed || version === undefined) {
    return { resolution: today, breakdown: current, check: "today" };
  }
  const charged = priceGroup(group, billed, spanResolutions.billed);
  const check = checkOf(
    version,
    billed,
    !charged.changedSpans && !charged.unexplainedSpans,
  );
  if (check !== "billed")
    return { resolution: today, breakdown: current, check };
  return {
    resolution: billed,
    breakdown: {
      ...charged,
      today: current.today,
      changedSpans: current.changedSpans,
      unrecordedSpans: current.unrecordedSpans,
      fromVersions: current.fromVersions,
    },
    check,
  };
};
