import React from "react";
import ColumnsButton, {
  ColumnsButtonProps,
} from "@/shared/ColumnsButton/ColumnsButton";
import {
  CatalogEntry,
  ModelPriceFieldDef,
  PRICE_FIELDS,
  PRICE_LABELS,
} from "@/lib/model-prices";
import { fieldColumnId } from "./PricesTable";
import { Tag } from "@/ui/tag";

const describeHidden = (labels: string[]) =>
  `Columns · ${labels.length} price ${
    labels.length === 1 ? "field" : "fields"
  } hidden: ${labels.join(", ")}`;

type PriceColumnsButtonProps = ColumnsButtonProps<CatalogEntry> & {
  customFields: ModelPriceFieldDef[];
};

const PriceColumnsButton: React.FC<PriceColumnsButtonProps> = ({
  customFields,
  ...props
}) => {
  const hiddenLabels = [
    ...PRICE_FIELDS.filter(
      (field) => !props.selectedColumns.includes(field),
    ).map((field) => PRICE_LABELS[field]),
    ...customFields
      .filter(
        (field) =>
          !props.selectedColumns.includes(fieldColumnId(field.field_key)),
      )
      .map((field) => field.label),
  ];

  return (
    <div className="relative flex">
      <ColumnsButton
        {...props}
        tooltip={hiddenLabels.length ? describeHidden(hiddenLabels) : undefined}
      />
      {hiddenLabels.length > 0 && (
        <Tag
          data-testid="hidden-price-columns"
          variant="gray"
          size="sm"
          className="pointer-events-none absolute -right-2 -top-2 rounded-full px-1"
        >
          +{hiddenLabels.length}
        </Tag>
      )}
    </div>
  );
};

export default PriceColumnsButton;
