import React, { useState } from "react";
import { Pencil } from "lucide-react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import { Popover, PopoverContent, PopoverTrigger } from "@/ui/popover";
import SelectBox from "@/shared/SelectBox/SelectBox";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import {
  MAX_LABEL_LENGTH,
  ModelPriceFieldDef,
  PRICED_FIELD_UNITS,
  PricedFieldUnit,
  describeRatePer,
  unitName,
} from "@/lib/model-prices";

export type FieldEdit = Pick<ModelPriceFieldDef, "label" | "unit" | "rate_per">;

const AMOUNTS = [
  { value: "1", label: "1" },
  { value: "1000", label: "1K" },
  { value: "1000000", label: "1M" },
];

type FieldEditPopoverProps = {
  field: ModelPriceFieldDef;
  // The backend refuses a new unit or amount on a field a model rates, so only a field this save adds can change them.
  isNew: boolean;
  usedBy: number;
  onDone: (edit: FieldEdit) => void;
};

const FieldEditPopover: React.FC<FieldEditPopoverProps> = ({
  field,
  isNew,
  usedBy,
  onDone,
}) => {
  const [open, setOpen] = useState(false);
  const [label, setLabel] = useState(field.label);
  const [unit, setUnit] = useState(field.unit);
  const [ratePer, setRatePer] = useState(field.rate_per);
  const name = label.trim();
  const isValid = Boolean(name) && name.length <= MAX_LABEL_LENGTH;

  const changeOpen = (next: boolean) => {
    if (next) {
      setLabel(field.label);
      setUnit(field.unit);
      setRatePer(field.rate_per);
    }
    setOpen(next);
  };

  return (
    <Popover open={open} onOpenChange={changeOpen}>
      <TooltipWrapper content="Edit field">
        <PopoverTrigger asChild>
          <Button
            variant="ghost"
            size="icon-3xs"
            className="shrink-0 text-light-slate"
            aria-label="Edit field"
          >
            <Pencil />
          </Button>
        </PopoverTrigger>
      </TooltipWrapper>
      <PopoverContent
        align="start"
        className="flex w-72 flex-col gap-3 p-3"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="field-edit-name">Name</Label>
          <Input
            id="field-edit-name"
            dimension="sm"
            value={label}
            maxLength={MAX_LABEL_LENGTH}
            onChange={(event) => setLabel(event.target.value)}
          />
        </div>
        <div className="flex flex-col gap-1.5">
          <span className="comet-body-s-accented">Priced per</span>
          {isNew ? (
            <div className="grid grid-cols-2 gap-2">
              <Label htmlFor="field-edit-amount" className="sr-only">
                Amount
              </Label>
              <SelectBox
                id="field-edit-amount"
                className="h-8"
                value={String(ratePer)}
                onChange={(value: string) => setRatePer(Number(value))}
                options={AMOUNTS}
              />
              <Label htmlFor="field-edit-unit" className="sr-only">
                Unit
              </Label>
              <SelectBox
                id="field-edit-unit"
                className="h-8"
                value={unit}
                onChange={(value: PricedFieldUnit) => setUnit(value)}
                options={PRICED_FIELD_UNITS.map((option) => ({
                  value: option,
                  label: unitName(option, 2),
                }))}
              />
            </div>
          ) : (
            <span className="comet-body-s">
              {describeRatePer(field.rate_per, field.unit)}
            </span>
          )}
        </div>
        <p className="comet-body-xs text-muted-slate">
          {usedBy > 1
            ? `Changes it for all ${usedBy} models`
            : "Only this model uses it"}
        </p>
        <div className="flex justify-end gap-2">
          <Button variant="outline" size="sm" onClick={() => setOpen(false)}>
            Cancel
          </Button>
          <Button
            size="sm"
            disabled={!isValid}
            onClick={() => {
              onDone({ label: name, unit, rate_per: ratePer });
              setOpen(false);
            }}
          >
            Done
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
};

export default FieldEditPopover;
