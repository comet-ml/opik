import React, { useEffect, useState } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { Pencil } from "lucide-react";

import { Button } from "@/ui/button";
import { Spinner } from "@/ui/spinner";
import { Textarea } from "@/ui/textarea";
import {
  Form,
  FormControl,
  FormDescription,
  FormErrorSkeleton,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
} from "@/ui/form";
import { useToast } from "@/ui/use-toast";
import { cn } from "@/lib/utils";
import { FORM_ERROR_FIELD_CLASS } from "@/constants/forms";
import { getApiErrorMessage } from "@/lib/api-error";
import CopyButton from "@/shared/CopyButton/CopyButton";
import WarningCallout from "@/shared/WarningCallout/WarningCallout";
import useGuardrailModelUpdateMutation from "@/api/guardrail-models/useGuardrailModelUpdateMutation";
import {
  GuardrailModelEditValues,
  guardrailModelEditSchema,
} from "@/v2/pages-shared/guardrails/GuardrailModelPanel/guardrailModelFormSchema";
import {
  GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
  GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
} from "@/constants/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

const toEditValues = (model: GuardrailModel): GuardrailModelEditValues => ({
  description: model.description ?? "",
  prompt: model.config.prompt,
});

type GuardrailModelPromptSectionProps = {
  model: GuardrailModel;
  canEdit: boolean;
  onUnsavedChange: (hasUnsavedEdit: boolean) => void;
};

const GuardrailModelPromptSection: React.FunctionComponent<
  GuardrailModelPromptSectionProps
> = ({ model, canEdit, onUnsavedChange }) => {
  const { toast } = useToast();
  const [isEditing, setIsEditing] = useState(false);
  const { mutateAsync: updateModel } = useGuardrailModelUpdateMutation();

  const form = useForm<GuardrailModelEditValues>({
    resolver: zodResolver(guardrailModelEditSchema),
    defaultValues: toEditValues(model),
  });

  const hasUnsavedEdit = isEditing && form.formState.isDirty;
  useEffect(() => {
    onUnsavedChange(hasUnsavedEdit);
  }, [hasUnsavedEdit, onUnsavedChange]);

  const startEditing = () => {
    form.reset(toEditValues(model));
    setIsEditing(true);
  };

  const saveHandler = form.handleSubmit(async (values) => {
    const update = {
      ...(values.prompt !== model.config.prompt && { prompt: values.prompt }),
      ...(values.description !== (model.description ?? "") && {
        description: values.description,
      }),
    };
    if (Object.keys(update).length === 0) {
      setIsEditing(false);
      return;
    }

    try {
      await updateModel({ modelId: model.id, update });
    } catch (error) {
      form.setError("root", {
        message: getApiErrorMessage(error, "Failed to save the model"),
      });
      return;
    }

    setIsEditing(false);
    toast({
      title: "Model updated",
      description:
        "prompt" in update
          ? "Checks use the new prompt from the next one; the next retrain trains on it."
          : `"${model.name}" has been updated.`,
    });
  });

  if (!isEditing) {
    return (
      <>
        <div className="flex items-center justify-between gap-2">
          <h2 className="comet-title-xs">Prompt</h2>
          <div className="flex items-center gap-1">
            <CopyButton
              text={model.config.prompt}
              tooltipText="Copy prompt"
              size="icon-2xs"
              variant="ghost"
            />
            {canEdit && (
              <Button variant="outline" size="2xs" onClick={startEditing}>
                <Pencil className="mr-1 size-3" />
                Edit
              </Button>
            )}
          </div>
        </div>
        <p className="comet-body-s mt-1 whitespace-pre-wrap break-words text-foreground">
          {model.config.prompt}
        </p>
        {model.description && (
          <>
            <h2 className="comet-title-xs mt-4">Description</h2>
            <p className="comet-body-s mt-1 whitespace-pre-wrap break-words text-foreground">
              {model.description}
            </p>
          </>
        )}
      </>
    );
  }

  return (
    <Form {...form}>
      <form className="flex flex-col gap-4" onSubmit={saveHandler}>
        <FormField
          control={form.control}
          name="prompt"
          render={({ field, fieldState }) => (
            <FormItem className="gap-1.5">
              <FormLabel>What the model should flag</FormLabel>
              <FormControl>
                <Textarea
                  {...field}
                  className={cn(
                    "min-h-24 text-sm",
                    fieldState.error && FORM_ERROR_FIELD_CLASS,
                  )}
                  maxLength={GUARDRAIL_MODEL_PROMPT_MAX_LENGTH}
                />
              </FormControl>
              {fieldState.error ? (
                <FormMessage />
              ) : (
                <FormDescription>
                  Checks use a new prompt from the next one, with no retrain;
                  the next retrain trains on it.
                </FormDescription>
              )}
              {model.serving_run &&
                field.value.trim() !== model.config.prompt && (
                  <WarningCallout>
                    The serving run was trained with the prompt the model had
                    then. Asking a different one can change how well it judges;
                    retrain on the new prompt to be sure of it.
                  </WarningCallout>
                )}
            </FormItem>
          )}
        />
        <FormField
          control={form.control}
          name="description"
          render={({ field, fieldState }) => (
            <FormItem className="gap-1.5">
              <FormLabel>
                Description{" "}
                <span className="font-normal text-foreground">(optional)</span>
              </FormLabel>
              <FormControl>
                <Textarea
                  {...field}
                  className={cn(
                    "min-h-16 text-sm",
                    fieldState.error && FORM_ERROR_FIELD_CLASS,
                  )}
                  maxLength={GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH}
                />
              </FormControl>
              <FormMessage />
            </FormItem>
          )}
        />
        {form.formState.errors.root?.message && (
          <FormErrorSkeleton>
            {form.formState.errors.root.message}
          </FormErrorSkeleton>
        )}
        <div className="flex items-center justify-end gap-2">
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={() => setIsEditing(false)}
            disabled={form.formState.isSubmitting}
          >
            Cancel
          </Button>
          <Button
            type="submit"
            size="sm"
            disabled={form.formState.isSubmitting || !form.formState.isDirty}
          >
            {form.formState.isSubmitting && (
              <Spinner size="small" className="mr-2" />
            )}
            Save changes
          </Button>
        </div>
      </form>
    </Form>
  );
};

export default GuardrailModelPromptSection;
