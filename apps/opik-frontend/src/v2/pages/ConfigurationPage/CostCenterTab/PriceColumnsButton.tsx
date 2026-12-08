import React from "react";
import ColumnsButton, {
  ColumnsButtonProps,
} from "@/shared/ColumnsButton/ColumnsButton";
import { CatalogEntry, PRICE_FIELDS, PRICE_LABELS } from "@/lib/model-prices";

const describeHidden = (labels: string[]) =>
  `Columns · ${labels.length} price ${
    labels.length === 1 ? "field" : "fields"
  } hidden: ${labels.join(", ")}`;

const PriceColumnsButton: React.FC<ColumnsButtonProps<CatalogEntry>> = (
  props,
) => {
  const hiddenLabels = PRICE_FIELDS.filter(
    (field) => !props.selectedColumns.includes(field),
  ).map((field) => PRICE_LABELS[field]);

  return (
    <div className="relative flex">
      <ColumnsButton
        {...props}
        tooltip={hiddenLabels.length ? describeHidden(hiddenLabels) : undefined}
      />
      {hiddenLabels.length > 0 && (
        <span
          data-testid="hidden-price-columns"
          className="pointer-events-none absolute -right-1.5 -top-1.5 flex h-3.5 min-w-3.5 items-center justify-center rounded-full border border-border bg-[var(--tag-gray-bg)] px-0.5 text-[9px] leading-none text-muted-slate dark:text-foreground"
        >
          +{hiddenLabels.length}
        </span>
      )}
    </div>
  );
};

export default PriceColumnsButton;
