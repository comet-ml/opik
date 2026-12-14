import React, { useId, useState } from "react";
import { Pencil, Plus, Trash2 } from "lucide-react";
import { Button } from "@/ui/button";
import { Tag } from "@/ui/tag";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import { useToast } from "@/ui/use-toast";
import useModelPriceCatalog from "@/api/model-prices/useModelPriceCatalog";
import {
  MAX_FIELDS,
  ModelPriceFieldDef,
  ModelPriceList,
  ModelPriceRow,
  PRICED_FIELD_CATEGORY_LABELS,
  countModels,
  describeBilling,
  describeRatePer,
  fieldsOf,
  isFieldInUseProblem,
  organizationListOf,
  replaceFields,
  rowLabel,
  rowsRating,
  UsageKeyRead,
  usageKeysRead,
} from "@/lib/model-prices";
import PricedFieldSheet from "./PricedFieldSheet";
import useSaveModelPrices, { SaveOutcome } from "./useSaveModelPrices";

type PricedFieldsPanelProps = {
  list: ModelPriceList;
  canEdit: boolean;
};

type EditorTarget = { field?: ModelPriceFieldDef };

const SHOWN_MODELS = 3;

const modelNames = (rows: ModelPriceRow[]) =>
  rows.map((row) => rowLabel(row)).join(", ");

const RatedOn: React.FC<{ rows: ModelPriceRow[] }> = ({ rows }) => {
  const [expanded, setExpanded] = useState(false);
  const listId = useId();
  const hidden = rows.length - SHOWN_MODELS;
  const shown = expanded || hidden <= 0 ? rows : rows.slice(0, SHOWN_MODELS);
  return (
    <div className="flex flex-col gap-0.5">
      <span>{countModels(rows.length)}</span>
      <span id={listId} className="comet-body-xs text-muted-slate">
        {modelNames(shown)}
        {hidden > 0 && (
          <Button
            variant="link"
            size="3xs"
            className="ml-1 h-auto p-0"
            aria-expanded={expanded}
            aria-controls={listId}
            onClick={() => setExpanded((current) => !current)}
          >
            {expanded ? "Show fewer" : `and ${hidden} more`}
          </Button>
        )}
      </span>
    </div>
  );
};

const UsageKeyCell: React.FC<{ field: ModelPriceFieldDef }> = ({ field }) => {
  const [first, ...others] = usageKeysRead(field);
  const withSource = (read: UsageKeyRead) =>
    read.source ? `${read.key} (${read.source})` : read.key;
  return (
    <TooltipWrapper
      content={
        <span className="flex flex-col gap-0.5 break-all font-mono">
          {[first, ...others].map((read) => (
            <span key={read.key}>{withSource(read)}</span>
          ))}
        </span>
      }
    >
      <span className="flex items-center gap-1">
        <span
          className="line-clamp-2 min-w-[26ch] max-w-[30ch] [overflow-wrap:anywhere]"
          data-testid="priced-field-usage-key"
        >
          {first.key.split(".").map((part, i) => (
            <React.Fragment key={i}>
              {i > 0 && (
                <>
                  .<wbr />
                </>
              )}
              {part}
            </React.Fragment>
          ))}
        </span>
        {others.length > 0 && (
          <span className="shrink-0 font-sans text-xs">+{others.length}</span>
        )}
      </span>
    </TooltipWrapper>
  );
};

const removeBlockedId = (field: ModelPriceFieldDef) =>
  `remove-blocked-${field.field_key}`;

const ADD_BLOCKED_ID = "add-field-blocked";
const ADD_BLOCKED_REASON = `Your organization has ${MAX_FIELDS} fields of its own, the most allowed. Remove one to add another.`;

const PricedFieldsPanel: React.FC<PricedFieldsPanelProps> = ({
  list,
  canEdit,
}) => {
  const fields = fieldsOf(list);
  const atFieldLimit = (list.fields?.length ?? 0) >= MAX_FIELDS;
  const [editor, setEditor] = useState<EditorTarget>();
  const [removing, setRemoving] = useState<ModelPriceFieldDef>();
  const { send } = useSaveModelPrices({ subject: "Priced fields" });
  const { refetch } = useModelPriceCatalog();
  const { toast } = useToast();

  // A dry run first, as the model drawer does, so a removal the backend refuses never half-saves.
  const remove = async (field: ModelPriceFieldDef) => {
    const request = replaceFields(
      list,
      (list.fields ?? []).filter((own) => own.field_key !== field.field_key),
    );
    // The backend names the rows by their place in the request, so the models are named from the latest list.
    const inUseMessage = async () => {
      let rows = rowsRating(request.rows, field.field_key);
      if (!rows.length) {
        const latest = await refetch();
        rows = rowsRating(
          latest?.data ? organizationListOf(latest.data).rows : [],
          field.field_key,
        );
      }
      return rows.length
        ? `${field.label} is still rated on ${modelNames(rows)}. Remove its rates from those models first.`
        : `${field.label} is still rated on a model. Remove its rates first.`;
    };
    // A conflict or a failed call is toasted by send; a refusal is toasted here, from the dry run or the save.
    const refused = async (outcome: SaveOutcome) => {
      if (outcome.kind !== "invalid") return;
      const inUse = outcome.errors.some(isFieldInUseProblem);
      const others = outcome.errors
        .filter((error) => !isFieldInUseProblem(error))
        .map((error) => error.message);
      toast({
        title: "Field not removed",
        description: [...(inUse ? [await inUseMessage()] : []), ...others].join(
          " ",
        ),
        variant: "destructive",
      });
    };
    const preview = await send(request, true);
    if (preview.kind !== "previewed") {
      await refused(preview);
      return;
    }
    await refused(await send(request, false));
  };

  return (
    <div className="flex flex-col gap-3" data-testid="priced-fields-panel">
      <div className="flex items-start justify-between gap-4">
        <p className="comet-body-s max-w-[720px] text-muted-slate">
          Fields Opik reads from each span&apos;s usage besides tokens. A field
          is usually added from a model&apos;s prices, by typing its usage key;
          here you can rename it or change how it&apos;s counted. Without a
          rate, a built-in field bills at Opik&apos;s built-in price, and your
          own fields cost nothing.
        </p>
        {canEdit && (
          <TooltipWrapper content={atFieldLimit ? ADD_BLOCKED_REASON : null}>
            <Button
              variant="outline"
              size="xs"
              aria-disabled={atFieldLimit || undefined}
              aria-describedby={atFieldLimit ? ADD_BLOCKED_ID : undefined}
              className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
              onClick={() => !atFieldLimit && setEditor({})}
            >
              <Plus className="mr-1 size-4" />
              Add field
            </Button>
          </TooltipWrapper>
        )}
        {canEdit && atFieldLimit && (
          <span id={ADD_BLOCKED_ID} className="sr-only">
            {ADD_BLOCKED_REASON}
          </span>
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
              const removeBlockedReason = `Rated on ${modelNames(rows)}. Remove its rates from those models first.`;
              return (
                <tr key={field.field_key} className="border-t">
                  <td className="px-3 py-2">
                    <span className="flex items-center gap-2">
                      {field.label}
                      {field.built_in && (
                        <Tag variant="gray" size="sm" className="shrink-0">
                          Built-in
                        </Tag>
                      )}
                    </span>
                  </td>
                  <td className="px-3 py-2 font-mono text-muted-slate">
                    <UsageKeyCell field={field} />
                  </td>
                  <td className="px-3 py-2">
                    {PRICED_FIELD_CATEGORY_LABELS[field.category] ??
                      field.category}
                  </td>
                  <td className="px-3 py-2">
                    {describeRatePer(field.rate_per, field.unit)}
                  </td>
                  <td className="px-3 py-2">{describeBilling(field)}</td>
                  <td className="px-3 py-2">
                    {inUse ? (
                      <RatedOn rows={rows} />
                    ) : (
                      <span className="text-muted-slate">-</span>
                    )}
                  </td>
                  <td className="whitespace-nowrap px-3 py-2">
                    {canEdit && !field.built_in && (
                      <span className="flex justify-end gap-1">
                        <Button
                          variant="ghost"
                          size="icon-sm"
                          aria-label={`Edit ${field.label}`}
                          onClick={() => setEditor({ field })}
                        >
                          <Pencil className="size-3.5" />
                        </Button>
                        <TooltipWrapper
                          content={inUse ? removeBlockedReason : "Remove field"}
                        >
                          <Button
                            variant="ghost"
                            size="icon-sm"
                            aria-label={`Remove ${field.label}`}
                            aria-disabled={inUse || undefined}
                            aria-describedby={
                              inUse ? removeBlockedId(field) : undefined
                            }
                            className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
                            onClick={() => !inUse && setRemoving(field)}
                          >
                            <Trash2 className="size-3.5" />
                          </Button>
                        </TooltipWrapper>
                        {inUse && (
                          <span id={removeBlockedId(field)} className="sr-only">
                            {removeBlockedReason}
                          </span>
                        )}
                      </span>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {editor && (
        <PricedFieldSheet
          open={Boolean(editor)}
          setOpen={(open) => !open && setEditor(undefined)}
          list={list}
          field={editor.field}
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
