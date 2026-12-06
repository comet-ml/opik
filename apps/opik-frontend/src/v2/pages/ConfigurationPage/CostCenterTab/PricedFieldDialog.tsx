import React, { useState } from "react";
import { Button } from "@/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/ui/dialog";
import { Input } from "@/ui/input";
import { Label } from "@/ui/label";
import { Textarea } from "@/ui/textarea";
import SelectBox from "@/shared/SelectBox/SelectBox";
import {
  ModelPriceFieldDef,
  ModelPriceList,
  ModelPriceProblem,
  PART_OF_LABELS,
  PRICED_FIELD_CATEGORIES,
  PRICED_FIELD_CATEGORY_LABELS,
  PRICED_FIELD_UNITS,
  PricedFieldCategory,
  PricedFieldPartOf,
  PricedFieldUnit,
  describeRatePer,
  fieldsOf,
  replaceFields,
  unitName,
  validateField,
} from "@/lib/model-prices";
import useSaveModelPrices, { failureMessageOf } from "./useSaveModelPrices";

const PART_OF_OPTIONS: PricedFieldPartOf[] = ["none", "input", "output"];

type PricedFieldDialogProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
  list: ModelPriceList;
  // The field being edited; absent adds one.
  field?: ModelPriceFieldDef;
};

const emptyField: ModelPriceFieldDef = {
  field_key: "",
  label: "",
  category: "request",
  unit: "request",
  rate_per: 1000,
  part_of: "none",
};

// The inputs that show their own problems; any other problem shows under the form.
const SHOWN_BY_FIELD = ["field_key", "label", "rate_per", "note"];

// "fields[2].label" and "label" both name the label input.
const matchesField = (problem: ModelPriceProblem, name: string) =>
  problem.field === name || Boolean(problem.field?.endsWith(`.${name}`));

const PricedFieldDialog: React.FC<PricedFieldDialogProps> = ({
  open,
  setOpen,
  list,
  field,
}) => {
  const isNew = !field;
  const [draft, setDraft] = useState<ModelPriceFieldDef>(field ?? emptyField);
  const [ratePer, setRatePer] = useState(String(draft.rate_per));
  const [problems, setProblems] = useState<ModelPriceProblem[]>([]);
  const [failure, setFailure] = useState<string>();
  const { send, isSaving } = useSaveModelPrices({ toastFailures: false });

  const change = (changes: Partial<ModelPriceFieldDef>) => {
    setProblems([]);
    setFailure(undefined);
    setDraft((current) => ({ ...current, ...changes }));
  };

  const ownFields = list.fields ?? [];
  const next: ModelPriceFieldDef = {
    ...draft,
    rate_per: /^\d+$/.test(ratePer.trim()) ? Number(ratePer.trim()) : NaN,
  };

  const save = async () => {
    const others = fieldsOf(list).filter(
      (other) => other.field_key !== field?.field_key,
    );
    const found = validateField(next, others);
    if (found.length) {
      setProblems(found);
      return;
    }
    const nextFields = isNew
      ? [...ownFields, next]
      : ownFields.map((own) =>
          own.field_key === field.field_key ? next : own,
        );
    const request = replaceFields(list, nextFields);
    const preview = await send(request, true);
    if (preview.kind === "invalid") {
      setProblems(preview.errors);
      return;
    }
    if (preview.kind !== "previewed") {
      setFailure(failureMessageOf(preview));
      return;
    }
    const outcome = await send(request, false);
    if (outcome.kind === "saved") {
      setOpen(false);
    } else if (outcome.kind === "invalid") {
      setProblems(outcome.errors);
    } else {
      setFailure(failureMessageOf(outcome));
    }
  };

  const problemsFor = (name: string) =>
    problems.filter((problem) => matchesField(problem, name));
  const otherProblems = problems.filter(
    (problem) => !SHOWN_BY_FIELD.some((name) => matchesField(problem, name)),
  );
  const errorsOf = (name: string) =>
    problemsFor(name).map((problem, i) => (
      <p key={i} className="comet-body-xs text-destructive">
        {problem.message}
      </p>
    ));

  const unitOptions = PRICED_FIELD_UNITS.map((unit) => ({
    value: unit,
    label: unitName(unit, 2),
  }));
  const categoryOptions = PRICED_FIELD_CATEGORIES.map((category) => ({
    value: category,
    label: PRICED_FIELD_CATEGORY_LABELS[category],
  }));
  const partOfOptions = PART_OF_OPTIONS.map((partOf) => ({
    value: partOf,
    label: PART_OF_LABELS[partOf],
  }));
  const quotedPer = Number.isInteger(next.rate_per)
    ? describeRatePer(next.rate_per, next.unit)
    : undefined;

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogContent className="max-w-lg sm:max-w-[560px]">
        <DialogHeader>
          <DialogTitle>
            {isNew ? "Add priced field" : "Edit priced field"}
          </DialogTitle>
          <DialogDescription>
            A priced field reads a number from each span&apos;s usage. Models
            bill it at the rate they set for it, and a model without a rate
            bills nothing for it.
          </DialogDescription>
        </DialogHeader>
        <div className="flex flex-col gap-4">
          <div className="space-y-1.5">
            <Label htmlFor="priced-field-key">Usage key</Label>
            <Input
              id="priced-field-key"
              placeholder="web_search_requests"
              value={draft.field_key}
              disabled={!isNew}
              onChange={(event) => change({ field_key: event.target.value })}
            />
            <p className="comet-body-xs text-light-slate">
              {isNew
                ? "The key spans report it under in usage. It can't change once saved."
                : "The key can't change. Add a new field to read another key."}
            </p>
            {errorsOf("field_key")}
          </div>
          <div className="space-y-1.5">
            <Label htmlFor="priced-field-label">Name</Label>
            <Input
              id="priced-field-label"
              placeholder="Web searches"
              value={draft.label}
              onChange={(event) => change({ label: event.target.value })}
            />
            {errorsOf("label")}
          </div>
          <div className="grid grid-cols-2 gap-3">
            <div className="space-y-1.5">
              <Label>Category</Label>
              <SelectBox
                value={draft.category}
                onChange={(category: PricedFieldCategory) =>
                  change({ category })
                }
                options={categoryOptions}
                testId="priced-field-category"
              />
            </div>
            <div className="space-y-1.5">
              <Label>Counted in</Label>
              <SelectBox
                value={draft.unit}
                onChange={(unit: PricedFieldUnit) => change({ unit })}
                options={unitOptions}
                testId="priced-field-unit"
              />
            </div>
          </div>
          <div className="space-y-1.5">
            <Label htmlFor="priced-field-rate-per">Rates are quoted per</Label>
            <Input
              id="priced-field-rate-per"
              inputMode="numeric"
              value={ratePer}
              onChange={(event) => {
                setProblems([]);
                setRatePer(event.target.value);
              }}
            />
            <p className="comet-body-xs text-light-slate">
              {quotedPer
                ? `A rate of $10 means $10 per ${quotedPer}.`
                : "A whole number, like 1 or 1000."}
            </p>
            {errorsOf("rate_per")}
          </div>
          <div className="space-y-1.5">
            <Label>Billing</Label>
            <SelectBox
              value={draft.part_of}
              onChange={(partOf: PricedFieldPartOf) =>
                change({ part_of: partOf })
              }
              options={partOfOptions}
              testId="priced-field-part-of"
            />
            <p className="comet-body-xs text-light-slate">
              {draft.part_of === "none"
                ? "Added on top of the token cost."
                : `Already counted in the ${draft.part_of} tokens, so those are taken out of the ${draft.part_of} line and billed at this rate instead.`}
            </p>
          </div>
          <div className="space-y-1.5">
            <Label htmlFor="priced-field-note">Note</Label>
            <Textarea
              id="priced-field-note"
              rows={2}
              value={draft.note ?? ""}
              onChange={(event) => change({ note: event.target.value })}
            />
            {errorsOf("note")}
          </div>
          {otherProblems.map((problem, i) => (
            <p key={i} className="comet-body-xs text-destructive">
              {problem.message}
            </p>
          ))}
          {failure && (
            <p className="comet-body-xs text-destructive">{failure}</p>
          )}
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={() => setOpen(false)}>
            Cancel
          </Button>
          <Button onClick={save} disabled={isSaving}>
            {isNew ? "Add field" : "Save field"}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
};

export default PricedFieldDialog;
