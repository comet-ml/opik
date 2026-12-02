import React, { useCallback, useEffect, useRef, useState } from "react";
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
import { validateTrainingDatasetFile } from "@/lib/file";
import { buildDocsUrl } from "@/v2/lib/utils";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import ResizableSidePanelTopBar from "@/shared/ResizableSidePanel/ResizableSidePanelTopBar";
import useGuardrailModelCreateMutation from "@/api/guardrail-models/useGuardrailModelCreateMutation";
import {
  GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
  GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
  GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
  GUARDRAIL_MODEL_NAME_MAX_LENGTH,
  GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
} from "@/constants/guardrail-models";
import TrainingDatasetDropzone from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingDatasetDropzone";
import {
  GuardrailModelFormValues,
  guardrailModelFormSchema,
} from "@/v2/pages-shared/guardrails/GuardrailModelPanel/guardrailModelFormSchema";

const DOCS_URL = buildDocsUrl("/guardrails/guardrails");

export const NAME_TAKEN_MESSAGE = "A model with this name already exists";

type TrainGuardrailModelPanelProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
};

/**
 * Creating a model: its name, a note for people, the prompt it judges with and the labelled file
 * its first training runs on, in one request. The file is checked twice, unequally: here its size,
 * its extension and its first rows, enough to catch the wrong file; everything that needs the whole
 * file stays on the server and comes back line-numbered against the same field.
 */
const TrainGuardrailModelPanel: React.FunctionComponent<
  TrainGuardrailModelPanelProps
> = ({ open, setOpen }) => {
  const { toast } = useToast();
  const { mutateAsync: createModel } = useGuardrailModelCreateMutation();

  const form = useForm<GuardrailModelFormValues>({
    resolver: zodResolver(guardrailModelFormSchema),
    // Corrected as they type, once they have left the field, so a long name is refused before the
    // file is attached rather than after Start training.
    mode: "onTouched",
    defaultValues: { name: "", description: "", prompt: "", file: undefined },
  });

  const { reset, setError, clearErrors } = form;

  // The same panel instance is reused, so it re-seeds every time it opens.
  useEffect(() => {
    if (!open) return;
    reset({ name: "", description: "", prompt: "", file: undefined });
  }, [open, reset]);

  const file = form.watch("file");
  const fileError = form.formState.errors.file?.message;
  const formError = form.formState.errors.root?.message;
  const isSubmitting = form.formState.isSubmitting;

  // Each pick is numbered, so the check of a file picked earlier cannot land on a later one; the
  // field is cleared at once, so a submit during the check has nothing to send.
  const pickRef = useRef(0);
  const [isValidating, setIsValidating] = useState(false);

  const handleFileSelect = useCallback(
    async (picked: File | undefined) => {
      const pick = ++pickRef.current;
      form.setValue("file", undefined as unknown as File, {
        shouldDirty: true,
      });
      clearErrors("file");
      if (!picked) {
        setIsValidating(false);
        return;
      }

      setIsValidating(true);
      const { file: accepted, errors } = await validateTrainingDatasetFile(
        picked,
        {
          maxSizeMB: GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
          maxTextLength: GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
        },
      );
      if (pick !== pickRef.current) return;
      setIsValidating(false);

      form.setValue("file", accepted as File, {
        shouldValidate: Boolean(accepted),
        shouldDirty: true,
      });
      if (errors) {
        setError("file", { message: errors.join("\n") });
      } else {
        clearErrors("file");
      }
    },
    [form, setError, clearErrors],
  );

  const handleClose = useCallback(() => setOpen(false), [setOpen]);

  const handleError = useCallback(
    (error: unknown) => {
      const status = get(error, ["response", "status"]);
      if (status === HttpStatusCode.Conflict) {
        // On the name field, so the attached file is not lost to a rename.
        setError("name", { message: NAME_TAKEN_MESSAGE });
        return;
      }
      if (status === HttpStatusCode.BadRequest) {
        // The rows the server refused, line by line, against the file they are about.
        setError("file", {
          message: getApiErrorMessage(error, "The file was refused"),
        });
        return;
      }
      // A 422 or anything else has no single field: shown at the foot of the panel.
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
      description: `"${values.name}" can be used in a rule once its training completes.`,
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
      blockOverlayClose={form.formState.isDirty}
      ignoreHotkeys={form.formState.isDirty}
      header={
        <ResizableSidePanelTopBar
          variant="form"
          title={<span className="comet-body-s-accented">New model</span>}
          onClose={handleClose}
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
                        placeholder="refund-promises"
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
                        placeholder="e.g. Does the text promise a refund or a discount the company does not offer?"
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
                        The yes/no question the model is trained and judges
                        with; examples are welcome. It can be edited later
                        without retraining.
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
                        errors={fileError ? fileError.split("\n") : undefined}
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
    </ResizableSidePanel>
  );
};

export default TrainGuardrailModelPanel;
