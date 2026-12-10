import React from "react";
import { Coins } from "lucide-react";
import { HoverCard, HoverCardContent, HoverCardTrigger } from "@/ui/hover-card";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { Span } from "@/types/traces";
import NoPriceNote from "./NoPriceNote";

type NoPriceChipProps = {
  spans: Pick<Span, "model" | "provider">[];
  scope: "span" | "trace";
};

const NoPriceChip: React.FC<NoPriceChipProps> = ({ spans, scope }) => {
  const isModelPricesEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.MODEL_PRICES_ENABLED,
  );

  if (!isModelPricesEnabled || !spans.length) return null;

  return (
    <HoverCard openDelay={200}>
      <HoverCardTrigger asChild>
        <div
          className="comet-body-s flex items-center gap-1 text-muted-slate"
          data-testid="data-viewer-no-price"
        >
          <Coins className="size-3.5 shrink-0" /> No price
        </div>
      </HoverCardTrigger>
      <HoverCardContent
        side="bottom"
        align="start"
        collisionPadding={16}
        className="w-[360px] max-w-[calc(100vw-32px)] p-3"
        data-testid="no-price-note"
        onClick={(event) => event.stopPropagation()}
      >
        <NoPriceNote spans={spans} scope={scope} />
      </HoverCardContent>
    </HoverCard>
  );
};

export default NoPriceChip;
