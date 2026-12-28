import React from "react";
import {
  CostOrigin,
  CostedSpan,
  ModelPriceResolution,
  billedCostOf,
  priceBilledSpan,
  reportedModelOf,
  spanCostOrigin,
  spanModelOf,
  usageRequestOf,
} from "@/lib/model-prices";
import useBilledPriceResolve from "@/api/model-prices/useBilledPriceResolve";
import CostCard, {
  CostLinesSkeleton,
  CostModelTitle,
  CostNote,
  CostSection,
} from "./CostCard";
import PriceDetails from "./PriceDetails";

type SpanPricesProps = {
  span: CostedSpan;
  origin: CostOrigin;
  resolution: ModelPriceResolution;
  billed?: ModelPriceResolution;
  title: React.ReactNode;
};

const SpanPrices: React.FC<SpanPricesProps> = ({
  span,
  origin,
  resolution: today,
  billed,
  title,
}) => {
  const { resolution, breakdown, check } = priceBilledSpan(span, today, billed);
  const { status, fromVersions } = breakdown.freshness;

  return (
    <PriceDetails
      title={title}
      resolution={resolution}
      lines={breakdown.lines}
      units={breakdown.units}
      today={breakdown.today}
      spans={{
        total: 1,
        changed: status === "changed" ? 1 : 0,
        unrecorded: status === "unrecorded" ? 1 : 0,
      }}
      fromVersions={fromVersions}
      showsPricesUsed={
        check === "billed" ||
        (status === "current" && origin.kind !== "unrecorded")
      }
      mismatch={breakdown.addsUp ? undefined : breakdown.hints}
      notice={
        origin.kind === "load_failed" && (
          <CostNote>
            Your organization&apos;s prices couldn&apos;t be loaded when this
            span ran, so Opik used the built-in prices.
          </CostNote>
        )
      }
      todayResolution={today}
      builtInChanged={check === "built_in_changed"}
    />
  );
};

type SpanCostBreakdownProps = {
  span: CostedSpan;
};

const SpanCostBreakdown: React.FC<SpanCostBreakdownProps> = ({ span }) => {
  const origin = spanCostOrigin(span);
  const model = spanModelOf(span);
  const isEstimated = origin.kind !== "client" && Boolean(model);
  const {
    data: resolution,
    billed,
    isPending,
    isRevalidating,
    isError,
  } = useBilledPriceResolve(
    {
      model,
      provider: span.provider || undefined,
      usage: usageRequestOf(span.usage),
    },
    span.total_estimated_cost_version,
    { enabled: isEstimated },
  );

  const title = model ? (
    <CostModelTitle
      model={model}
      provider={span.provider || undefined}
      reportedModel={reportedModelOf(span)}
    />
  ) : null;

  const renderNote = (note: React.ReactNode) => (
    <CostSection>
      {title}
      {note}
    </CostSection>
  );

  const renderBody = () => {
    if (origin.kind === "client") {
      return renderNote(
        <CostNote>
          Cost sent by your app; Opik didn&apos;t estimate it.
        </CostNote>,
      );
    }
    if (!model) {
      return renderNote(
        <CostNote>
          This span has no model, so there are no prices to show.
        </CostNote>,
      );
    }
    if (isError) {
      return renderNote(
        <CostNote>Couldn&apos;t load the prices for this model.</CostNote>,
      );
    }
    if (isPending || isRevalidating || !resolution) {
      return renderNote(<CostLinesSkeleton />);
    }
    return (
      <SpanPrices
        span={span}
        origin={origin}
        resolution={resolution}
        billed={billed}
        title={title}
      />
    );
  };

  return <CostCard total={billedCostOf(span)}>{renderBody()}</CostCard>;
};

export default SpanCostBreakdown;
