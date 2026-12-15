import React from "react";
import { Braces } from "lucide-react";
import { Button } from "@/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/ui/popover";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import ExplainerIcon from "@/shared/ExplainerIcon/ExplainerIcon";
import {
  MAX_FIELDS,
  ModelPriceFieldDef,
  ModelPriceRow,
  countRowsRating,
  describeRatePer,
} from "@/lib/model-prices";

const describeModels = (count: number) =>
  count === 1 ? "1 model" : `${count} models`;

type CustomFieldsButtonProps = {
  fields: ModelPriceFieldDef[];
  rows: ModelPriceRow[];
};

const CustomFieldsButton: React.FC<CustomFieldsButtonProps> = ({
  fields,
  rows,
}) => {
  const sorted = [...fields].sort((left, right) =>
    left.label.localeCompare(right.label),
  );
  const count = `${sorted.length} of ${MAX_FIELDS}`;

  return (
    <Popover>
      <TooltipWrapper content={`Custom fields · ${count}`}>
        <PopoverTrigger asChild>
          <Button variant="outline" size="icon-sm" aria-label="Custom fields">
            <Braces />
          </Button>
        </PopoverTrigger>
      </TooltipWrapper>
      <PopoverContent align="end" className="w-80 p-0">
        <div className="flex items-center justify-between border-b px-4 py-2.5">
          <span className="comet-body-s-accented flex items-center gap-1">
            Custom fields
            <ExplainerIcon
              description={`What your organization prices besides tokens, like web searches or API calls. It can have up to ${MAX_FIELDS}, and a field no model prices is removed when you save.`}
            />
          </span>
          <span className="comet-body-xs text-muted-slate">{count}</span>
        </div>
        {sorted.length ? (
          <ol
            aria-label="Custom fields"
            className="comet-custom-scrollbar max-h-56 overflow-y-auto py-1"
          >
            {sorted.map((field, index) => (
              <li key={field.field_key} className="flex gap-2 py-1.5 pl-2 pr-4">
                <span className="comet-body-xs w-4 shrink-0 text-right tabular-nums text-foreground">
                  {index + 1}
                </span>
                <span className="flex min-w-0 flex-col">
                  <span className="comet-body-xs">{field.label}</span>
                  <span className="text-[11px] leading-4 text-muted-slate [overflow-wrap:anywhere]">
                    {`${field.field_key} · per ${describeRatePer(
                      field.rate_per,
                      field.unit,
                    )} · ${describeModels(countRowsRating(rows, field.field_key))}`}
                  </span>
                </span>
              </li>
            ))}
          </ol>
        ) : (
          <p className="comet-body-xs px-4 py-2.5 text-muted-slate">
            No custom fields yet.
          </p>
        )}
        <p className="comet-body-xs border-t px-4 py-2.5 text-muted-slate">
          To add one, type its usage key in a model&apos;s Add price.
        </p>
      </PopoverContent>
    </Popover>
  );
};

export default CustomFieldsButton;
