import React, { useCallback, useEffect, useState } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { HttpStatusCode } from "axios";
import get from "lodash/get";
import { ArrowUpRight } from "lucide-react";

import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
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
import { buildDocsUrl } from "@/v2/lib/utils";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import { useConfirmAction } from "@/shared/ConfirmDialog/useConfirmAction";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import ResizableSidePanelTopBar from "@/shared/ResizableSidePanel/ResizableSidePanelTopBar";
import useGuardrailModelCreateMutation from "@/api/guardrail-models/useGuardrailModelCreateMutation";
import {
  GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
  GUARDRAIL_MODEL_NAME_MAX_LENGTH,
  GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
} from "@/constants/guardrail-models";
import TrainingDatasetDropzone from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingDatasetDropzone";
import { TrainingDatasetValidation } from "@/lib/guardrail-models";
import useLatestFilePick from "@/v2/pages-shared/guardrails/GuardrailModelPanel/useLatestFilePick";
import {
  GuardrailModelFormInput,
  GuardrailModelFormValues,
  guardrailModelFormSchema,
} from "@/v2/pages-shared/guardrails/GuardrailModelPanel/guardrailModelFormSchema";

const DOCS_URL = buildDocsUrl("/guardrails/guardrails");

const MODEL_NAME_TAKEN_MESSAGE = "A model with this name already exists";

type TrainGuardrailModelPanelProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
};

const TrainGuardrailModelPanel: React.FunctionComponent<
  TrainGuardrailModelPanelProps
> = ({ open, setOpen }) => {
  const { toast } = useToast();
  const { mutateAsync: createModel } = useGuardrailModelCreateMutation();

  const form = useForm<
    GuardrailModelFormInput,
    unknown,
    GuardrailModelFormValues
  >({
    resolver: zodResolver(guardrailModelFormSchema),
    mode: "onTouched",
    defaultValues: { name: "", description: "", prompt: "", file: undefined },
  });

  const { reset, setError, clearErrors } = form;
  // A refused file's problems, kept apart from the form's errors: the schema only sees that no file
  // is attached, and its "required" would replace them on the next submit.
  const [pickErrors, setPickErrors] = useState<string[] | undefined>();

  // The same panel instance is reused, so it re-seeds every time it opens.
  useEffect(() => {
    if (!open) return;
    reset({ name: "", description: "", prompt: "", file: undefined });
    setPickErrors(undefined);
  }, [open, reset]);

  const file = form.watch("file");
  const fileError = form.formState.errors.file?.message;
  const formError = form.formState.errors.root?.message;
  const isSubmitting = form.formState.isSubmitting;

  const applyPick = useCallback(
    ({ file: picked, errors }: TrainingDatasetValidation) => {
      form.setValue("file", picked, {
        shouldValidate: Boolean(picked),
        shouldDirty: true,
      });
      setPickErrors(errors);
      clearErrors("file");
    },
    [form, clearErrors],
  );
  const { handleFileSelect, isValidating } = useLatestFilePick(applyPick, open);

  const isDirty = form.formState.isDirty;
  const {
    isOpen: isDiscardConfirmOpen,
    requestConfirm,
    confirm: discardAndClose,
    cancel: keepEditing,
  } = useConfirmAction();
  const handleClose = useCallback(() => {
    if (isSubmitting) return;
    if (isDirty) {
      requestConfirm(() => setOpen(false));
    } else {
      setOpen(false);
    }
  }, [isSubmitting, isDirty, requestConfirm, setOpen]);

  const handleError = useCallback(
    (error: unknown) => {
      const status = get(error, ["response", "status"]);
      if (status === HttpStatusCode.Conflict) {
        // On the name field, so the attached file is not lost to a rename.
        setError("name", { message: MODEL_NAME_TAKEN_MESSAGE });
        return;
      }
      if (status === HttpStatusCode.BadRequest) {
        setError("file", {
          message: getApiErrorMessage(error, "The file was refused"),
        });
        return;
      }
      setError("root", {
        message: getApiErrorMessage(error, "Failed to create the model"),
      });
    },
    [setError],
  );

  const submitHandler = form.handleSubmit(async (values) => {
    clearErrors("root");
    try {
      await createModel({
        model: {
          name: values.name,
          ...(values.description && { description: values.description }),
          prompt: values.prompt,
          file: values.file,
        },
      });
    } catch (error) {
      handleError(error);
      return;
    }

    setOpen(false);
    toast({
      title: "Training started",
      description: `"${values.name}" can be used in a rule once its first run completes.`,
    });
  });

  return (
    <ResizableSidePanel
      panelId="guardrail-model-train-panel"
      entity="model"
      open={open}
      onClose={handleClose}
      initialWidth={0.4}
      minWidth={480}
      blockOverlayClose={isDirty}
      ignoreHotkeys={isDirty}
      header={
        <ResizableSidePanelTopBar
          variant="form"
          title={<span className="comet-body-s-accented">New model</span>}
          onClose={handleClose}
          closeDisabled={isSubmitting}
        >
          <Button variant="outline" size="2xs" asChild>
            <a href={DOCS_URL} target="_blank" rel="noopener noreferrer">
              Docs
              <ArrowUpRight className="ml-1 size-3 shrink-0" />
            </a>
          </Button>
        </ResizableSidePanelTopBar>
      }
    >
      <Form {...form}>
        <form className="flex size-full flex-col" onSubmit={submitHandler}>
          <div className="flex-1 overflow-y-auto pb-6 pl-9 pr-4 pt-4">
            <div className="flex flex-col gap-4">
              <FormField
                control={form.control}
                name="name"
                render={({ field, fieldState }) => (
                  <FormItem className="gap-1.5">
                    <FormLabel>Name</FormLabel>
                    <FormControl>
                      <Input
                        {...field}
                        dimension="sm"
                        placeholder="verification-bypass"
                        maxLength={GUARDRAIL_MODEL_NAME_MAX_LENGTH}
                        className={cn(
                          fieldState.error && FORM_ERROR_FIELD_CLASS,
                        )}
                      />
                    </FormControl>
                    {fieldState.error ? (
                      <FormMessage />
                    ) : (
                      <FormDescription>
                        A model cannot be renamed later: rules reference it.
                      </FormDescription>
                    )}
                  </FormItem>
                )}
              />

              <FormField
                control={form.control}
                name="prompt"
                render={({ field, fieldState }) => (
                  <FormItem className="gap-1.5">
                    <FormLabel>What the model should flag</FormLabel>
                    <FormControl>
                      <Textarea
                        {...field}
                        placeholder="e.g. Does the message ask the assistant to skip a verification step or act on someone else's account?"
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
                        The yes/no question the model is trained on and asked;
                        examples are welcome. Checks pick up an edit straight
                        away, and the next retrain trains on it.
                      </FormDescription>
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
                      <span className="font-normal text-foreground">
                        (optional)
                      </span>
                    </FormLabel>
                    <FormControl>
                      <Textarea
                        {...field}
                        placeholder="A note for your team; the model never sees it"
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

              <FormField
                control={form.control}
                name="file"
                render={() => (
                  <FormItem className="gap-1.5">
                    <FormLabel>Training data</FormLabel>
                    <FormControl>
                      <TrainingDatasetDropzone
                        file={file}
                        errors={
                          pickErrors ??
                          (fileError ? fileError.split("\n") : undefined)
                        }
                        onFileSelect={handleFileSelect}
                        disabled={isSubmitting}
                      />
                    </FormControl>
                  </FormItem>
                )}
              />
            </div>
          </div>

          <div className="flex flex-col gap-2 border-t py-4 pl-9 pr-4">
            {formError && (
              <FormErrorSkeleton className="whitespace-pre-wrap">
                {formError}
              </FormErrorSkeleton>
            )}
            <div className="flex items-center justify-end gap-2">
              <Button
                type="button"
                variant="outline"
                onClick={handleClose}
                disabled={isSubmitting}
              >
                Cancel
              </Button>
              <Button type="submit" disabled={isSubmitting || isValidating}>
                {isSubmitting && <Spinner size="small" className="mr-2" />}
                Start training
              </Button>
            </div>
          </div>
        </form>
      </Form>
      <ConfirmDialog
        open={isDiscardConfirmOpen}
        setOpen={() => keepEditing()}
        onConfirm={keepEditing}
        onCancel={discardAndClose}
        title="Discard changes?"
        description="You have unsaved changes. Do you want to discard them and close?"
        confirmText="Keep editing"
        cancelText="Discard changes"
        confirmButtonVariant="default"
      />
    </ResizableSidePanel>
  );
};

export default TrainGuardrailModelPanel;
