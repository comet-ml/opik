import React, { useMemo, useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
import {
  ModelCostGroup,
  SpanCostGroups,
  costsMatch,
  groupSpanCosts,
  hasCustomRates,
  priceGroup,
  usageForPrices,
  usageRequestOf,
} from "@/lib/model-prices";
import { formatExactCost } from "@/lib/money";
import { cn, formatCount } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { formatTokens } from "./format";
import { Span } from "@/types/traces";
import useModelPriceResolve from "@/api/model-prices/useModelPriceResolve";
import useModelPriceResolveBatch from "@/api/model-prices/useModelPriceResolveBatch";
import CostCard, { CostLinesSkeleton, CostNote } from "./CostCard";
import PriceDetails from "./PriceDetails";

const ROW_GRID =
  "grid grid-cols-[minmax(0,1fr)_2.5rem_4rem_4rem_5.5rem] items-start gap-x-2";

const NO_GROUPS: SpanCostGroups = {
  groups: [],
  sentByApp: { spans: 0, cost: 0 },
  total: 0,
};

type ModelGroupDetailsProps = {
  group: ModelCostGroup;
};

const ModelGroupDetails: React.FC<ModelGroupDetailsProps> = ({ group }) => {
  const usage = useMemo(() => usageForPrices(group.spans), [group]);
  const {
    data: resolution,
    isPending,
    isRevalidating,
    isError,
  } = useModelPriceResolve(
    {
      model: group.model,
      provider: group.provider || undefined,
      usage,
    },
    { enabled: Boolean(group.model) },
  );
  // Custom rates charge each span for its own usage, so the spans are priced one by one only when the row has them.
  const needsSpanPrices = Boolean(resolution && hasCustomRates(resolution));
  const spanRequests = useMemo(
    () =>
      group.spans.map((span) => ({
        model: group.model,
        provider: group.provider || undefined,
        usage: usageRequestOf(span.usage),
      })),
    [group],
  );
  const spanPrices = useModelPriceResolveBatch(spanRequests, {
    enabled: needsSpanPrices,
  });
  // Without each span's prices the group's own explanation still shows the token lines, with a note where they don't
  // add up.
  const usesSpanPrices = needsSpanPrices && !spanPrices.isError;
  const spanResolutions = usesSpanPrices ? spanPrices.data : undefined;
  const breakdown = useMemo(
    () =>
      resolution ? priceGroup(group, resolution, spanResolutions) : undefined,
    [group, resolution, spanResolutions],
  );

  if (!group.model) {
    return (
      <CostNote>
        {`${
          group.spans.length === 1 ? "This span has" : "These spans have"
        } no model, so there are no prices to show.`}
      </CostNote>
    );
  }
  if (isError) {
    return <CostNote>Couldn&apos;t load the prices for this model.</CostNote>;
  }
  if (
    isPending ||
    isRevalidating ||
    !resolution ||
    !breakdown ||
    (usesSpanPrices && spanPrices.isPending)
  ) {
    return <CostLinesSkeleton />;
  }

  return (
    <PriceDetails
      resolution={resolution}
      lines={breakdown.lines}
      units={breakdown.units}
      today={breakdown.today}
      spans={{
        total: group.spans.length,
        changed: breakdown.changedSpans,
        unrecorded: breakdown.unrecordedSpans,
      }}
      fromVersions={breakdown.fromVersions}
      showsPricesUsed={!breakdown.changedSpans && !breakdown.unrecordedSpans}
      mismatch={breakdown.unexplainedSpans > 0 ? breakdown.hints : undefined}
    />
  );
};

type ModelGroupRowProps = {
  group: ModelCostGroup;
};

const ModelGroupRow: React.FC<ModelGroupRowProps> = ({ group }) => {
  const [isExpanded, setIsExpanded] = useState(false);
  const ExpandIcon = isExpanded ? ChevronDown : ChevronRight;
  const name = group.model || "Unknown model";

  return (
    <div className="flex flex-col gap-2">
      <button
        type="button"
        className={cn(
          ROW_GRID,
          "comet-body-xs rounded-sm text-left tabular-nums hover:bg-muted",
        )}
        onClick={() => setIsExpanded((expanded) => !expanded)}
        aria-expanded={isExpanded}
      >
        <span className="flex min-w-0 items-start gap-1">
          <ExpandIcon className="mt-0.5 size-3.5 shrink-0 text-muted-slate" />
          <TooltipWrapper
            content={[name, group.provider].filter(Boolean).join(" · ")}
          >
            <span className="flex min-w-0 flex-col">
              <span className="truncate">{name}</span>
              {group.provider && (
                <span className="truncate text-muted-slate">
                  {group.provider}
                </span>
              )}
            </span>
          </TooltipWrapper>
        </span>
        <span className="text-right">{group.spans.length}</span>
        <span className="text-right">{formatTokens(group.inputTokens)}</span>
        <span className="text-right">{formatTokens(group.outputTokens)}</span>
        <span className="text-right">{formatExactCost(group.cost)}</span>
      </button>
      {isExpanded && (
        <div className="ml-4 border-l pl-3">
          <ModelGroupDetails group={group} />
        </div>
      )}
    </div>
  );
};

type ModelCostBreakdownProps = {
  spans: Span[];
  total: number;
  entity: "trace" | "thread";
  isPending: boolean;
  isError: boolean;
  scopeNote?: string;
};

const ModelCostBreakdown: React.FC<ModelCostBreakdownProps> = ({
  spans,
  total,
  entity,
  isPending,
  isError,
  scopeNote,
}) => {
  // A thread's spans arrive one trace at a time, and the card shows a skeleton until all of them are in, so
  // grouping before that would read every span's usage again for each trace that resolves.
  const {
    groups,
    sentByApp,
    total: spansTotal,
  } = useMemo(
    () => (isPending || isError ? NO_GROUPS : groupSpanCosts(spans)),
    [spans, isPending, isError],
  );
  const spanCount =
    groups.reduce((count, group) => count + group.spans.length, 0) +
    sentByApp.spans;

  const renderTotalNote = () => {
    if (scopeNote) return <CostNote>{scopeNote}</CostNote>;
    if (costsMatch(spansTotal, total)) return null;
    return (
      <CostNote>
        {`The spans found add up to ${formatExactCost(
          spansTotal,
        )}, not the ${entity}'s ${formatExactCost(total)}.`}
      </CostNote>
    );
  };

  const renderBody = () => {
    if (isError) {
      return (
        <CostNote>Couldn&apos;t load the spans of this {entity}.</CostNote>
      );
    }
    if (isPending) return <CostLinesSkeleton />;
    if (!spanCount) {
      return <CostNote>No spans with a cost were found.</CostNote>;
    }
    if (!groups.length) {
      return (
        <div className="flex flex-col gap-2">
          <CostNote>
            {sentByApp.spans === 1
              ? "Cost sent by your app; Opik didn't estimate it."
              : "Costs sent by your app; Opik didn't estimate them."}
          </CostNote>
          {renderTotalNote()}
        </div>
      );
    }
    return (
      <div className="flex flex-col gap-2">
        <div
          className={cn(ROW_GRID, "comet-body-xs text-muted-slate")}
          aria-hidden
        >
          <span>Model</span>
          <span className="text-right">Spans</span>
          <span className="text-right">Input tok</span>
          <span className="text-right">Output tok</span>
          <span className="text-right">Cost</span>
        </div>
        {groups.map((group) => (
          <ModelGroupRow key={group.key} group={group} />
        ))}
        {sentByApp.spans > 0 && (
          <div className={cn(ROW_GRID, "comet-body-xs tabular-nums")}>
            <span className="truncate pl-[18px]">Sent by your app</span>
            <span className="text-right">{sentByApp.spans}</span>
            <span className="text-right text-muted-slate">—</span>
            <span className="text-right text-muted-slate">—</span>
            <span className="text-right">
              {formatExactCost(sentByApp.cost)}
            </span>
          </div>
        )}
        {sentByApp.spans > 0 && (
          <span className="comet-body-xs text-muted-slate">
            Your app sent these costs; Opik didn&apos;t estimate them.
          </span>
        )}
        {renderTotalNote()}
      </div>
    );
  };

  return (
    <CostCard
      total={total}
      subtitle={
        isPending || isError
          ? undefined
          : [
              `${formatCount(spanCount, "span", formatTokens)} with a cost`,
              groups.length > 0 && formatCount(groups.length, "model"),
            ]
              .filter(Boolean)
              .join(" · ")
      }
    >
      {renderBody()}
    </CostCard>
  );
};

export default ModelCostBreakdown;
