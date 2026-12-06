import React, { useState } from "react";
import { Pencil, Plus, Trash2 } from "lucide-react";
import { Button } from "@/ui/button";
import { Tag } from "@/ui/tag";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import { useToast } from "@/ui/use-toast";
import {
  MAX_FIELDS,
  ModelPriceFieldDef,
  ModelPriceList,
  PART_OF_LABELS,
  PRICED_FIELD_CATEGORY_LABELS,
  describeRatePer,
  fieldsOf,
  replaceFields,
  rowLabel,
  rowsRating,
} from "@/lib/model-prices";
import PricedFieldDialog from "./PricedFieldDialog";
import useSaveModelPrices, { SaveOutcome } from "./useSaveModelPrices";

type PricedFieldsPanelProps = {
  list: ModelPriceList;
  canEdit: boolean;
};

type DialogTarget = { field?: ModelPriceFieldDef };

const PricedFieldsPanel: React.FC<PricedFieldsPanelProps> = ({
  list,
  canEdit,
}) => {
  const fields = fieldsOf(list);
  const ownCount = list.fields?.length ?? 0;
  const [dialog, setDialog] = useState<DialogTarget>();
  const [removing, setRemoving] = useState<ModelPriceFieldDef>();
  const { send } = useSaveModelPrices();
  const { toast } = useToast();

  // A dry run first, as the model drawer does, so a removal the backend refuses never half-saves.
  const remove = async (field: ModelPriceFieldDef) => {
    const request = replaceFields(
      list,
      (list.fields ?? []).filter((own) => own.field_key !== field.field_key),
    );
    // A conflict or a failed call is toasted by send; a refusal is toasted here, from the dry run or the save.
    const refused = (outcome: SaveOutcome) => {
      if (outcome.kind === "invalid") {
        toast({
          title: "Field not removed",
          description: outcome.errors.map((error) => error.message).join(" "),
          variant: "destructive",
        });
      }
    };
    const preview = await send(request, true);
    if (preview.kind !== "previewed") {
      refused(preview);
      return;
    }
    refused(await send(request, false));
  };

  return (
    <div className="flex flex-col gap-3" data-testid="priced-fields-panel">
      <div className="flex items-start justify-between gap-4">
        <p className="comet-body-s max-w-[720px] text-muted-slate">
          Fields Opik reads from each span&apos;s usage besides tokens. Set a
          rate for one on a model to bill it there; without a rate it costs
          nothing.
        </p>
        {canEdit && (
          <Button
            variant="outline"
            size="xs"
            disabled={ownCount >= MAX_FIELDS}
            onClick={() => setDialog({})}
          >
            <Plus className="mr-1 size-4" />
            Add field
          </Button>
        )}
      </div>
      <div className="overflow-x-auto rounded-md border">
        <table className="comet-body-s w-full">
          <thead className="bg-muted text-left text-muted-slate">
            <tr>
              <th className="px-3 py-2 font-normal">Field</th>
              <th className="px-3 py-2 font-normal">Usage key</th>
              <th className="px-3 py-2 font-normal">Category</th>
              <th className="px-3 py-2 font-normal">Rates quoted per</th>
              <th className="px-3 py-2 font-normal">Billing</th>
              <th className="px-3 py-2 font-normal">Rated on</th>
              <th className="w-20 px-3 py-2" />
            </tr>
          </thead>
          <tbody>
            {fields.map((field) => {
              const rows = rowsRating(list.rows, field.field_key);
              const inUse = rows.length > 0;
              return (
                <tr key={field.field_key} className="border-t">
                  <td className="px-3 py-2">
                    <span className="flex items-center gap-2">
                      {field.label}
                      {field.built_in && (
                        <Tag variant="gray" size="sm">
                          Built-in
                        </Tag>
                      )}
                    </span>
                  </td>
                  <td className="px-3 py-2 font-mono text-muted-slate">
                    {field.field_key}
                  </td>
                  <td className="px-3 py-2">
                    {PRICED_FIELD_CATEGORY_LABELS[field.category] ??
                      field.category}
                  </td>
                  <td className="px-3 py-2">
                    {describeRatePer(field.rate_per, field.unit)}
                  </td>
                  <td className="px-3 py-2">
                    {PART_OF_LABELS[field.part_of] ?? field.part_of}
                  </td>
                  <td className="px-3 py-2">
                    {inUse ? (
                      <TooltipWrapper
                        content={rows.map((row) => rowLabel(row)).join(", ")}
                      >
                        <span>
                          {rows.length === 1
                            ? "1 model"
                            : `${rows.length} models`}
                        </span>
                      </TooltipWrapper>
                    ) : (
                      <span className="text-muted-slate">-</span>
                    )}
                  </td>
                  <td className="px-3 py-2">
                    {canEdit && !field.built_in && (
                      <span className="flex justify-end gap-1">
                        <Button
                          variant="ghost"
                          size="icon-sm"
                          aria-label={`Edit ${field.label}`}
                          onClick={() => setDialog({ field })}
                        >
                          <Pencil className="size-3.5" />
                        </Button>
                        <TooltipWrapper
                          content={
                            inUse
                              ? "Remove its rate from every model first"
                              : "Remove field"
                          }
                        >
                          <span>
                            <Button
                              variant="ghost"
                              size="icon-sm"
                              aria-label={`Remove ${field.label}`}
                              disabled={inUse}
                              onClick={() => setRemoving(field)}
                            >
                              <Trash2 className="size-3.5" />
                            </Button>
                          </span>
                        </TooltipWrapper>
                      </span>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {dialog && (
        <PricedFieldDialog
          open={Boolean(dialog)}
          setOpen={(open) => !open && setDialog(undefined)}
          list={list}
          field={dialog.field}
        />
      )}
      {removing && (
        <ConfirmDialog
          open={Boolean(removing)}
          setOpen={(open) => !open && setRemoving(undefined)}
          title={`Remove ${removing.label}?`}
          description="Spans saved after this don't read this field. Spans already saved keep their cost."
          confirmText="Remove field"
          confirmButtonVariant="destructive"
          onConfirm={() => remove(removing)}
        />
      )}
    </div>
  );
};

export default PricedFieldsPanel;
