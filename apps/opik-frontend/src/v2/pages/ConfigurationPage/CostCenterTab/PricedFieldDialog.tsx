import React, { useState } from "react";
import isEqual from "lodash/isEqual";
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
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import {
  ModelPriceFieldDef,
  ModelPriceList,
  ModelPriceProblem,
  PART_OF_LABELS,
  MAX_RATE_PER,
  PRICED_FIELD_CATEGORIES,
  PRICED_FIELD_CATEGORY_LABELS,
  PRICED_FIELD_UNITS,
  PricedFieldCategory,
  PricedFieldPartOf,
  PricedFieldUnit,
  countModels,
  describeRatePer,
  fieldsOf,
  isFieldInUseProblem,
  replaceFields,
  rowLabel,
  rowsRating,
  unitName,
  validateField,
} from "@/lib/model-prices";
import useSaveModelPrices, { failureMessageOf } from "./useSaveModelPrices";

const PART_OF_OPTIONS: PricedFieldPartOf[] = ["none", "input", "output"];

type PricedFieldDialogProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
  list: ModelPriceList;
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

const SHOWN_BY_FIELD = ["field_key", "label", "rate_per", "note"];

const FORM_ID = "priced-field-form";

const LOCKED_HINT_ID = "priced-field-locked";
const errorIdOf = (name: string) => `priced-field-${name}-error`;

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
  const [isConfirmingDiscard, setIsConfirmingDiscard] = useState(false);
  const { send, isSaving } = useSaveModelPrices({
    toastFailures: false,
    subject: "Priced fields",
  });
  const rated = field ? rowsRating(list.rows, field.field_key) : [];
  const isBillingLocked = rated.length > 0;
  const showsPartOf = draft.unit === "token" || draft.part_of !== "none";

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

  const isDirty = !isEqual(next, field ?? emptyField);
  const requestClose = () =>
    isDirty ? setIsConfirmingDiscard(true) : setOpen(false);

  const readable = (found: ModelPriceProblem[]) =>
    found.map((problem) => {
      if (isFieldInUseProblem(problem)) {
        return {
          ...problem,
          message: rated.length
            ? `Rated on ${rated.map((row) => rowLabel(row)).join(", ")}; remove its rates to change how it's billed.`
            : "Models rate this field; remove its rates to change how it's billed.",
        };
      }
      return problem.message.trim()
        ? problem
        : {
            ...problem,
            message: "The field couldn't be saved. Check it and try again.",
          };
    });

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
      setProblems(readable(preview.errors));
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
      setProblems(readable(outcome.errors));
    } else {
      setFailure(failureMessageOf(outcome));
    }
  };

  const problemsFor = (name: string) =>
    problems.filter((problem) => matchesField(problem, name));
  const otherProblems = problems.filter(
    (problem) => !SHOWN_BY_FIELD.some((name) => matchesField(problem, name)),
  );
  const errorsOf = (name: string) => {
    const found = problemsFor(name);
    if (!found.length) return null;
    return (
      <div id={errorIdOf(name)}>
        {found.map((problem, i) => (
          <p key={i} className="comet-body-xs text-destructive">
            {problem.message}
          </p>
        ))}
      </div>
    );
  };
  const describedBy = (name: string, ...hints: (string | false)[]) => {
    const ids = [
      ...hints.filter(Boolean),
      problemsFor(name).length && errorIdOf(name),
    ].filter(Boolean);
    return {
      "aria-invalid": problemsFor(name).length > 0 || undefined,
      "aria-describedby": ids.length ? ids.join(" ") : undefined,
    };
  };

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
  const quotedPer =
    Number.isInteger(next.rate_per) &&
    next.rate_per > 0 &&
    next.rate_per <= MAX_RATE_PER
      ? describeRatePer(next.rate_per, next.unit)
      : undefined;

  return (
    <Dialog
      open={open}
      onOpenChange={(isOpen) => (isOpen ? setOpen(true) : requestClose())}
    >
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
        <form
          id={FORM_ID}
          className="flex flex-col gap-4"
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            save();
          }}
        >
          <div className="space-y-1.5">
            <Label htmlFor="priced-field-key">Usage key</Label>
            <Input
              id="priced-field-key"
              placeholder="web_search_requests"
              value={draft.field_key}
              disabled={!isNew}
              onChange={(event) => change({ field_key: event.target.value })}
              {...describedBy("field_key", "priced-field-key-hint")}
            />
            <p
              id="priced-field-key-hint"
              className="comet-body-xs text-light-slate"
            >
              {isNew ? (
                <span>
                  Use the key exactly as the provider&apos;s usage reports it,
                  with dots for nested keys: for example{" "}
                  <code className="font-mono">
                    server_tool_use.web_search_requests
                  </code>{" "}
                  for Anthropic web searches. It can&apos;t change once saved.
                </span>
              ) : (
                <span>
                  The key can&apos;t change. Add a new field to read another
                  key.
                </span>
              )}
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
              {...describedBy("label")}
            />
            {errorsOf("label")}
          </div>
          {isBillingLocked && (
            <p id={LOCKED_HINT_ID} className="comet-body-xs text-muted-slate">
              {`Rated on ${countModels(rated.length)}; remove its rates to change how it's billed.`}
            </p>
          )}
          <div className="grid grid-cols-2 gap-3">
            <div className="space-y-1.5">
              <Label htmlFor="priced-field-category">Category</Label>
              <SelectBox
                id="priced-field-category"
                value={draft.category}
                onChange={(category: PricedFieldCategory) =>
                  change({ category })
                }
                options={categoryOptions}
                testId="priced-field-category"
              />
            </div>
            <div className="space-y-1.5">
              <Label htmlFor="priced-field-unit">Counted in</Label>
              <SelectBox
                id="priced-field-unit"
                value={draft.unit}
                disabled={isBillingLocked}
                onChange={(unit: PricedFieldUnit) =>
                  change(
                    unit === "token" ? { unit } : { unit, part_of: "none" },
                  )
                }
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
              disabled={isBillingLocked}
              onChange={(event) => {
                setProblems([]);
                setRatePer(event.target.value);
              }}
              {...describedBy(
                "rate_per",
                "priced-field-rate-per-hint",
                isBillingLocked && LOCKED_HINT_ID,
              )}
            />
            <p
              id="priced-field-rate-per-hint"
              className="comet-body-xs text-light-slate"
            >
              {quotedPer
                ? `A rate of $10 means $10 per ${quotedPer}.`
                : "A whole number, like 1 or 1000."}
            </p>
            {errorsOf("rate_per")}
          </div>
          {showsPartOf && (
            <div className="space-y-1.5">
              <Label htmlFor="priced-field-part-of">Billing</Label>
              <SelectBox
                id="priced-field-part-of"
                value={draft.part_of}
                disabled={isBillingLocked}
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
          )}
          <div className="space-y-1.5">
            <Label htmlFor="priced-field-note">Note</Label>
            <Textarea
              id="priced-field-note"
              rows={2}
              value={draft.note ?? ""}
              onChange={(event) => change({ note: event.target.value })}
              {...describedBy("note")}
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
        </form>
        <DialogFooter>
          <Button variant="outline" onClick={requestClose}>
            Cancel
          </Button>
          <Button type="submit" form={FORM_ID} disabled={isSaving}>
            {isNew ? "Add field" : "Save field"}
          </Button>
        </DialogFooter>
        <ConfirmDialog
          open={isConfirmingDiscard}
          setOpen={setIsConfirmingDiscard}
          onConfirm={() => setOpen(false)}
          title="Discard your changes?"
          description="Your changes to this field aren't saved yet."
          confirmText="Discard"
          cancelText="Keep editing"
          confirmButtonVariant="destructive"
        />
      </DialogContent>
    </Dialog>
  );
};

export default PricedFieldDialog;
