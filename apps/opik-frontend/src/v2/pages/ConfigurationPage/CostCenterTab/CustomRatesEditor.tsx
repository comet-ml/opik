import React from "react";
import { Plus, Trash2 } from "lucide-react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import SelectBox from "@/shared/SelectBox/SelectBox";
import {
  MAX_RATES_PER_ROW,
  ModelPriceFieldDef,
  ModelPriceProblem,
  PART_OF_LABELS,
  billingOf,
  describeRate,
  describeRatePer,
  fieldByKey,
} from "@/lib/model-prices";

export type RateLine = {
  id: number;
  fieldKey: string;
  rate: string;
};

type CustomRatesEditorProps = {
  lines: RateLine[];
  fields: ModelPriceFieldDef[];
  readOnly: boolean;
  problemsOf: (line: RateLine) => ModelPriceProblem[];
  generalProblems: ModelPriceProblem[];
  onAdd: () => void;
  onChange: (id: number, changes: Partial<RateLine>) => void;
  onRemove: (id: number) => void;
};

const CustomRatesEditor: React.FC<CustomRatesEditorProps> = ({
  lines,
  fields,
  readOnly,
  problemsOf,
  generalProblems,
  onAdd,
  onChange,
  onRemove,
}) => {
  const byKey = fieldByKey(fields);
  const used = new Set(lines.map((line) => line.fieldKey));
  const canAdd =
    !readOnly &&
    lines.length < MAX_RATES_PER_ROW &&
    fields.some((field) => !used.has(field.field_key));

  if (readOnly) {
    if (!lines.length) return null;
    return (
      <div className="space-y-1.5" data-testid="custom-rates">
        <h4 className="comet-body-s-accented">Custom rates</h4>
        {lines.map((line) => (
          <p key={line.id} className="comet-body-s">
            {describeRate({ field_key: line.fieldKey, rate: line.rate }, byKey)}
          </p>
        ))}
      </div>
    );
  }

  return (
    <div className="space-y-2" data-testid="custom-rates">
      <div className="space-y-0.5">
        <h4 className="comet-body-s-accented">Custom rates</h4>
        <p className="comet-body-xs text-light-slate">
          Bill what a span reports beyond tokens, like web searches or audio
          seconds. Without a rate here, a built-in field bills at Opik&apos;s
          built-in price and your own fields cost nothing on this model.
        </p>
      </div>
      {lines.map((line) => {
        const field = byKey.get(line.fieldKey);
        const partOf = field ? billingOf(field) : "none";
        const problems = problemsOf(line);
        const pickerId = `custom-rate-field-${line.id}`;
        const errorId = `custom-rate-error-${line.id}`;
        const options = fields
          .filter(
            (option) =>
              option.field_key === line.fieldKey || !used.has(option.field_key),
          )
          .map((option) => ({
            value: option.field_key,
            label: option.label,
            description: option.field_key,
          }));
        return (
          <div key={line.id} className="space-y-1">
            <div className="grid grid-cols-[minmax(0,1fr)_140px_32px] items-center gap-2">
              <Label htmlFor={pickerId} className="sr-only">
                Field
              </Label>
              <SelectBox
                id={pickerId}
                value={line.fieldKey}
                onChange={(fieldKey: string) => onChange(line.id, { fieldKey })}
                options={options}
                placeholder="Pick a field"
                testId={`custom-rate-field-${line.id}`}
              />
              <Input
                aria-label={`Rate for ${field?.label ?? "this field"}`}
                inputMode="decimal"
                placeholder="0.00"
                value={line.rate}
                onChange={(event) =>
                  onChange(line.id, { rate: event.target.value })
                }
                aria-invalid={problems.length > 0 || undefined}
                aria-describedby={problems.length ? errorId : undefined}
              />
              <Button
                variant="ghost"
                size="icon-sm"
                aria-label={`Remove ${field?.label ?? "this"} rate`}
                onClick={() => onRemove(line.id)}
              >
                <Trash2 className="size-3.5" />
              </Button>
            </div>
            {field && (
              <p className="comet-body-xs text-light-slate">
                {`$ per ${describeRatePer(field.rate_per, field.unit)} of ${
                  field.field_key
                }`}
                {partOf !== "none" &&
                  ` · ${PART_OF_LABELS[partOf]}, so they're taken out of that line and billed at this rate instead`}
              </p>
            )}
            {problems.length > 0 && (
              <div id={errorId}>
                {problems.map((problem, i) => (
                  <p key={i} className="comet-body-xs text-destructive">
                    {problem.message}
                  </p>
                ))}
              </div>
            )}
          </div>
        );
      })}
      {generalProblems.map((problem, i) => (
        <p key={i} className="comet-body-xs text-destructive">
          {problem.message}
        </p>
      ))}
      {canAdd && (
        <Button variant="outline" size="sm" onClick={onAdd}>
          <Plus className="mr-1.5 size-3.5" />
          Add custom rate
        </Button>
      )}
    </div>
  );
};

export default CustomRatesEditor;
