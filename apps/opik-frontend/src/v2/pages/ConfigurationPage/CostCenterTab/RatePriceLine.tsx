import React, { useEffect, useRef } from "react";
import { Trash2 } from "lucide-react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { cn } from "@/lib/utils";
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
  };
};

const RatePriceLine: React.FC<RatePriceLineProps> = ({
  line,
  field,
  isNewField,
  groups,
  readOnly,
  problems,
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
  const unit = field ? describeRateUnit(field) : undefined;

  useEffect(() => {
    if (focusRate) rateRef.current?.focus();
  }, [focusRate]);

  const perUnit = line.rate.trim()
    ? field && describePerUnit(line.rate, field)
    : field?.built_in
      ? "= built-in price"
      : field && "= not billed";

  return (
    <div className="space-y-1" data-testid="custom-rate-line">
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
            {fieldEditor && field && (
              <FieldEditPopover
                field={field}
                isNew={isNewField}
                usedBy={fieldEditor.usedBy}
                onDone={fieldEditor.onDone}
              />
            )}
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
            aria-describedby={problems.length ? errorId : undefined}
            onChange={(event) => onRateChange(event.target.value)}
          />
          {unit && (
            <span className="comet-body-xs pointer-events-none absolute right-3 top-1/2 max-w-[6.5rem] -translate-y-1/2 truncate text-light-slate">
              {unit}
            </span>
          )}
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
      <div className={cn(PRICE_ROW_GRID, "comet-body-xs text-light-slate")}>
        <span className="break-words">
          {isNewField && field ? (
            <span className="inline-flex items-center gap-1">
              {`New field: ${field.label}`}
              {fieldEditor && (
                <FieldEditPopover
                  field={field}
                  isNew
                  usedBy={fieldEditor.usedBy}
                  onDone={fieldEditor.onDone}
                />
              )}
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
    </div>
  );
};

export default RatePriceLine;
