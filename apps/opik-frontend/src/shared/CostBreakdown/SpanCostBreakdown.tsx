import React from "react";
import {
  CostOrigin,
  CostedSpan,
  ModelPriceResolution,
  billedCostOf,
  priceSpan,
  spanCostOrigin,
  spanModelOf,
  usageRequestOf,
} from "@/lib/model-prices";
import useModelPriceResolve from "@/api/model-prices/useModelPriceResolve";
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
  title: React.ReactNode;
};

const SpanPrices: React.FC<SpanPricesProps> = ({
  span,
  origin,
  resolution,
  title,
}) => {
  const breakdown = priceSpan(span, resolution);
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
      showsPricesUsed={status === "current" && origin.kind !== "unrecorded"}
      mismatch={breakdown.addsUp ? undefined : breakdown.hints}
      notice={
        origin.kind === "load_failed" && (
          <CostNote>
            Your organization&apos;s prices couldn&apos;t be loaded when this
            span ran, so Opik used the built-in prices.
          </CostNote>
        )
      }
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
    isPending,
    isRevalidating,
    isError,
  } = useModelPriceResolve(
    {
      model,
      provider: span.provider || undefined,
      usage: usageRequestOf(span.usage),
    },
    { enabled: isEstimated },
  );

  const title = model ? (
    <CostModelTitle model={model} provider={span.provider || undefined} />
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
        title={title}
      />
    );
  };

  return <CostCard total={billedCostOf(span)}>{renderBody()}</CostCard>;
};

export default SpanCostBreakdown;
