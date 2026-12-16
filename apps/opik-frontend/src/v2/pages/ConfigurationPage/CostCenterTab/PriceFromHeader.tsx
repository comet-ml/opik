import React from "react";
import { HeaderContext } from "@tanstack/react-table";
import { Info } from "lucide-react";
import HeaderWrapper from "@/shared/DataTableHeaders/HeaderWrapper";
import useSortableHeader from "@/shared/DataTableHeaders/useSortableHeader";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import PriceFromTag from "@/shared/CostBreakdown/PriceFromTag";
import {
  CatalogEntry,
  CatalogType,
  catalogTypeLabel,
} from "@/lib/model-prices";

const LEGEND: { type: CatalogType; label?: string; meaning: string }[] = [
  { type: "default", meaning: "Opik's public price for the model" },
  { type: "override", meaning: "Your price, used instead of Opik's" },
  {
    type: "custom",
    meaning: "A model Opik has no price for, priced by your organization",
  },
  {
    type: "alias",
    label: "gpt-4o-mini",
    meaning: "This name uses that model's prices",
  },
  {
    type: "override",
    label: "Your row gpt-4o",
    meaning: "Your row for that model prices this name too, like a dated one",
  },
];

const PriceFromLegend: React.FC = () => (
  // One column as wide as the widest tag, so every tag is that width and no wider.
  <div className="grid grid-cols-[max-content_1fr] items-center gap-x-3 gap-y-2 py-1">
    {LEGEND.map(({ type, label, meaning }) => (
      <React.Fragment key={meaning}>
        <PriceFromTag
          type={type}
          label={label ?? catalogTypeLabel(type)}
          size="sm"
          className="w-full"
        />
        <span className="comet-body-xs">{meaning}</span>
      </React.Fragment>
    ))}
  </div>
);

const PriceFromHeader = (context: HeaderContext<CatalogEntry, unknown>) => {
  const { column } = context;
  const { className, onClickHandler, renderSort } = useSortableHeader({
    column,
    withSeparator: true,
  });

  return (
    <HeaderWrapper
      metadata={column.columnDef.meta}
      tableMetadata={context.table.options.meta}
      className={className}
      onClick={onClickHandler}
    >
      <span className="truncate">{column.columnDef.meta?.header}</span>
      <TooltipWrapper stopClickPropagation content={<PriceFromLegend />}>
        <Info
          className="size-3.5 shrink-0 text-light-slate"
          aria-label="What Price from means"
          onClick={(event) => event.stopPropagation()}
        />
      </TooltipWrapper>
      {renderSort()}
    </HeaderWrapper>
  );
};

export default PriceFromHeader;
