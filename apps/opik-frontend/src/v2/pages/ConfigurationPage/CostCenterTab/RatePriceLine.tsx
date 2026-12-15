import React, { useEffect, useRef, useState } from "react";
import { Pencil, Trash2 } from "lucide-react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { cn } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import {
  ModelPriceFieldDef,
  ModelPriceProblem,
  describePerUnit,
  describeRateUnit,
} from "@/lib/model-prices";
import PriceFieldCombobox, {
  PriceFieldGroup,
  PriceFieldOption,
} from "./PriceFieldCombobox";
import FieldEditPopover, { FieldEdit } from "./FieldEditPopover";

export type RateLine = {
  id: number;
  fieldKey: string;
  rate: string;
  isTyped?: boolean;
  pickedAsNew?: boolean;
};

export const KeyName: React.FC<{ name: string }> = ({ name }) => (
  <>
    {name.split("_").map((part, index) => (
      <React.Fragment key={index}>
        {index > 0 && (
          <>
            _<wbr />
          </>
        )}
        {part}
      </React.Fragment>
    ))}
  </>
);

export const READ_ONLY_INPUT = "bg-muted hover:shadow-none";

// A grid, not flex-1: the field picker's padding would widen its column, and
// the line under each price has to start where the boxes above it start.
export const PRICE_ROW_GRID =
  "grid grid-cols-[minmax(0,1fr)_minmax(0,1fr)_2rem] gap-2";

type RatePriceLineProps = {
  line: RateLine;
  field?: ModelPriceFieldDef;
  isNewField: boolean;
  groups: PriceFieldGroup[];
  readOnly: boolean;
  problems: ModelPriceProblem[];
  warnings: string[];
  autoFocus: boolean;
  focusRate: boolean;
  onKeyChange: (fieldKey: string) => void;
  onPick: (option: PriceFieldOption) => void;
  onCommit: () => void;
  onRateChange: (rate: string) => void;
  onRemove: () => void;
  fieldEditor?: {
    usedBy: number;
    onDone: (edit: FieldEdit) => void;
    autoOpen: boolean;
    onAutoOpened: () => void;
  };
};

const EditFieldButton: React.FC<{ onClick: () => void }> = ({ onClick }) => (
  <TooltipWrapper content="Edit field">
    <Button
      variant="ghost"
      size="icon-3xs"
      className="shrink-0 text-light-slate"
      aria-label="Edit field"
      onClick={onClick}
    >
      <Pencil />
    </Button>
  </TooltipWrapper>
);

const RatePriceLine: React.FC<RatePriceLineProps> = ({
  line,
  field,
  isNewField,
  groups,
  readOnly,
  problems,
  warnings,
  autoFocus,
  focusRate,
  onKeyChange,
  onPick,
  onCommit,
  onRateChange,
  onRemove,
  fieldEditor,
}) => {
  const rateRef = useRef<HTMLInputElement>(null);
  const name = isNewField
    ? undefined
    : field?.label || line.fieldKey || undefined;
  const errorId = `custom-rate-error-${line.id}`;
  const warningId = `custom-rate-warning-${line.id}`;
  const describedBy = [
    problems.length > 0 && errorId,
    warnings.length > 0 && warningId,
  ]
    .filter(Boolean)
    .join(" ");
  const unit = field ? describeRateUnit(field) : undefined;
  const [isEditingField, setIsEditingField] = useState(false);
  const canEditField = Boolean(fieldEditor && field);
  const autoOpen = fieldEditor?.autoOpen ?? false;
  const onAutoOpened = fieldEditor?.onAutoOpened;

  useEffect(() => {
    if (focusRate) rateRef.current?.focus();
  }, [focusRate]);

  useEffect(() => {
    if (!autoOpen) return;
    setIsEditingField(true);
    onAutoOpened?.();
  }, [autoOpen, onAutoOpened]);

  const perUnit = line.rate.trim()
    ? field && describePerUnit(line.rate, field)
    : field?.built_in
      ? "= built-in price"
      : field && "= not billed";

  const editField = () => setIsEditingField(true);
  const priceRow = (
    <div className={cn(PRICE_ROW_GRID, "items-center")}>
      {line.isTyped && !readOnly ? (
        <PriceFieldCombobox
          label="Field or usage key"
          value={line.fieldKey}
          groups={groups}
          hasError={problems.length > 0}
          autoFocus={autoFocus}
          onValueChange={onKeyChange}
          onPick={onPick}
          onCommit={onCommit}
        />
      ) : (
        <div className="comet-body-s flex h-8 min-w-0 items-center gap-1 rounded-md bg-muted px-3">
          <span className="truncate">{name}</span>
          {canEditField && <EditFieldButton onClick={editField} />}
        </div>
      )}
      <div className="relative">
        <span className="comet-body-s pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-muted-slate">
          $
        </span>
        <Input
          ref={rateRef}
          dimension="sm"
          inputMode="decimal"
          className={cn("pl-7", unit && "pr-28", readOnly && READ_ONLY_INPUT)}
          aria-label={`Rate for ${name ?? field?.label ?? "this price"}`}
          placeholder={field?.built_in ? "Built-in price" : "No price"}
          value={line.rate}
          readOnly={readOnly}
          aria-invalid={problems.length > 0 || undefined}
          aria-describedby={describedBy || undefined}
          onChange={(event) => onRateChange(event.target.value)}
        />
        {unit &&
          (canEditField ? (
            <button
              type="button"
              className="comet-body-xs absolute right-3 top-1/2 max-w-[6.5rem] -translate-y-1/2 truncate text-light-slate hover:text-foreground hover:underline"
              aria-label={`Priced per: ${unit.slice(1)}`}
              onClick={editField}
            >
              {unit}
            </button>
          ) : (
            <span className="comet-body-xs pointer-events-none absolute right-3 top-1/2 max-w-[6.5rem] -translate-y-1/2 truncate text-light-slate">
              {unit}
            </span>
          ))}
      </div>
      {readOnly ? (
        <span className="w-8" />
      ) : (
        <Button
          variant="ghost"
          size="icon-sm"
          aria-label={`Remove ${name ?? field?.label ?? "this price"}`}
          onClick={onRemove}
        >
          <Trash2 className="size-3.5" />
        </Button>
      )}
    </div>
  );

  return (
    <div className="space-y-1" data-testid="custom-rate-line">
      {/* Always wrapped, so the row isn't remounted, losing the key being typed, when it turns into a new field. */}
      <FieldEditPopover
        field={field}
        isNew={isNewField}
        usedBy={fieldEditor?.usedBy ?? 0}
        onDone={(edit) => fieldEditor?.onDone(edit)}
        open={canEditField && isEditingField}
        onOpenChange={setIsEditingField}
        onClosed={() => rateRef.current?.focus()}
      >
        {priceRow}
      </FieldEditPopover>
      <div className={cn(PRICE_ROW_GRID, "comet-body-xs text-light-slate")}>
        <span className="break-words">
          {isNewField && field ? (
            <span className="inline-flex items-center gap-1">
              {`New field: ${field.label}`}
              {canEditField && <EditFieldButton onClick={editField} />}
            </span>
          ) : (
            <KeyName name={field?.field_key ?? line.fieldKey} />
          )}
        </span>
        {problems.length > 0 ? (
          <div id={errorId} className="col-span-2 space-y-1 break-words">
            {problems.map((problem, i) => (
              <p key={i} className="text-destructive">
                {problem.message}
              </p>
            ))}
          </div>
        ) : (
          <span className="truncate">{perUnit}</span>
        )}
      </div>
      {warnings.length > 0 && (
        <div id={warningId} className="space-y-1 break-words">
          {warnings.map((warning, i) => (
            <p
              key={i}
              className="comet-body-xs text-warning-box-text"
              data-testid="custom-rate-warning"
            >
              {warning}
            </p>
          ))}
        </div>
      )}
    </div>
  );
};

export default RatePriceLine;
