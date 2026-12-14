import React from "react";
import { Coins } from "lucide-react";
import { HoverCard, HoverCardContent, HoverCardTrigger } from "@/ui/hover-card";
import { tagVariants } from "@/ui/tag";
import { cn } from "@/lib/utils";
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
        {/* Framed like the Tag chips beside it, but a button, as a Tag is a div that Tab never reaches. */}
        <button
          type="button"
          className={cn(
            tagVariants({ size: "lg" }),
            "flex items-center gap-1.5 px-2 focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-ring",
          )}
          data-testid="data-viewer-no-price"
        >
          <Coins className="size-3.5 shrink-0" /> No price
        </button>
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
