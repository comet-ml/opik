import React, { useEffect, useRef, useState } from "react";
import { Lock } from "lucide-react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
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

const titleOf = (isNew: boolean) => (isNew ? "New field" : "Edit field");

const AMOUNTS = [
  { value: "1", label: "1" },
  { value: "1000", label: "1K" },
  { value: "1000000", label: "1M" },
];

type FieldEditFormProps = {
  field: ModelPriceFieldDef;
  // The backend refuses a new unit or amount on a field a model rates, so only a field this save adds can change them.
  isNew: boolean;
  usedBy: number;
  draft: React.MutableRefObject<FieldEdit | undefined>;
  onDone: (edit: FieldEdit) => void;
  onCancel: () => void;
};

// Mounted each time the popover opens, so it starts from the field as it is then.
const FieldEditForm: React.FC<FieldEditFormProps> = ({
  field,
  isNew,
  usedBy,
  draft,
  onDone,
  onCancel,
}) => {
  const [label, setLabel] = useState(field.label);
  const [unit, setUnit] = useState(field.unit);
  const [ratePer, setRatePer] = useState(field.rate_per);
  const name = label.trim();
  const isValid = Boolean(name) && name.length <= MAX_LABEL_LENGTH;
  const isChanged =
    name !== field.label || unit !== field.unit || ratePer !== field.rate_per;

  useEffect(() => {
    draft.current =
      isValid && isChanged
        ? { label: name, unit, rate_per: ratePer }
        : undefined;
    return () => {
      draft.current = undefined;
    };
  }, [draft, isValid, isChanged, name, unit, ratePer]);

  const done = () =>
    isChanged ? onDone({ label: name, unit, rate_per: ratePer }) : onCancel();

  return (
    <>
      <div className="flex flex-col">
        <span className="comet-body-s-accented">{titleOf(isNew)}</span>
        <span className="comet-body-xs text-muted-slate [overflow-wrap:anywhere]">
          {field.field_key}
        </span>
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor="field-edit-name">Name</Label>
        <Input
          id="field-edit-name"
          dimension="sm"
          value={label}
          maxLength={MAX_LABEL_LENGTH}
          onChange={(event) => setLabel(event.target.value)}
          onKeyDown={(event) => {
            if (event.key !== "Enter") return;
            event.preventDefault();
            if (isValid) done();
          }}
        />
        <p className="comet-body-xs text-muted-slate">
          {usedBy > 1
            ? `Changes it for all ${usedBy} models`
            : "Only this model reuses this field"}
        </p>
      </div>
      <div className="flex flex-col gap-1.5">
        <Label>Priced per</Label>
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
          <TooltipWrapper content="Can't change once a model prices it">
            <div className="comet-body-s flex h-8 items-center gap-2 rounded-md bg-muted px-3 text-muted-slate">
              <Lock className="size-3.5 shrink-0" />
              <span className="truncate">
                {describeRatePer(field.rate_per, field.unit)}
              </span>
            </div>
          </TooltipWrapper>
        )}
      </div>
      <div className="flex justify-end gap-2 pt-1">
        <Button variant="outline" size="sm" onClick={onCancel}>
          Cancel
        </Button>
        <Button size="sm" disabled={!isValid} onClick={done}>
          Done
        </Button>
      </div>
    </>
  );
};

type FieldEditPopoverProps = Omit<
  FieldEditFormProps,
  "onCancel" | "field" | "draft"
> & {
  field?: ModelPriceFieldDef;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onClosed: () => void;
  children: React.ReactNode;
};

const FieldEditPopover: React.FC<FieldEditPopoverProps> = ({
  field,
  open,
  onOpenChange,
  onClosed,
  onDone,
  children,
  ...form
}) => {
  // A unit picked and then a click into the rate box would otherwise be lost without a word, leaving the rate quoted
  // per the wrong amount, so a click outside keeps the edit as Done does; only Cancel and Escape drop it.
  const draft = useRef<FieldEdit | undefined>(undefined);

  return (
    <Popover open={open} onOpenChange={onOpenChange}>
      <PopoverAnchor asChild>{children}</PopoverAnchor>
      <PopoverContent
        align="start"
        aria-label={titleOf(form.isNew)}
        className="flex w-72 flex-col gap-3 p-3"
        onClick={(event) => event.stopPropagation()}
        onInteractOutside={() => {
          if (draft.current) onDone(draft.current);
        }}
        onCloseAutoFocus={(event) => {
          event.preventDefault();
          onClosed();
        }}
      >
        {field && (
          <FieldEditForm
            {...form}
            field={field}
            draft={draft}
            onDone={(edit) => {
              onDone(edit);
              onOpenChange(false);
            }}
            onCancel={() => onOpenChange(false)}
          />
        )}
      </PopoverContent>
    </Popover>
  );
};

export default FieldEditPopover;
