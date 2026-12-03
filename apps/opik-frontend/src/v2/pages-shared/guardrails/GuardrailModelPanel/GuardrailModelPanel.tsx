import React, {
  useCallback,
  useEffect,
  useRef,
  useMemo,
  useState,
} from "react";
import { Link } from "@tanstack/react-router";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import {
  ArrowUpRight,
  Database,
  Gauge,
  Pencil,
  RefreshCw,
  ShieldCheck,
  Trash,
  TrendingDown,
  XCircle,
} from "lucide-react";

import { Button } from "@/ui/button";
import { Description } from "@/ui/description";
import { Separator } from "@/ui/separator";
import { Spinner } from "@/ui/spinner";
import { StatCard } from "@/ui/stat-card";
import { Tag } from "@/ui/tag";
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
import { formatDate } from "@/lib/date";
import { getApiErrorMessage } from "@/lib/api-error";
import { buildDocsUrl } from "@/v2/lib/utils";
import useAppStore from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import CopyButton from "@/shared/CopyButton/CopyButton";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import ResizableSidePanel from "@/shared/ResizableSidePanel/ResizableSidePanel";
import ResizableSidePanelTopBar from "@/shared/ResizableSidePanel/ResizableSidePanelTopBar";
import useGuardrailModelById from "@/api/guardrail-models/useGuardrailModelById";
import useGuardrailModelUpdateMutation from "@/api/guardrail-models/useGuardrailModelUpdateMutation";
import useGuardrailTrainingRunCancelMutation from "@/api/guardrail-models/useGuardrailTrainingRunCancelMutation";
import ModelActiveTag from "@/v2/pages-shared/guardrails/GuardrailModel/ModelActiveTag";
import TrainingRunStatusPill from "@/v2/pages-shared/guardrails/GuardrailModel/TrainingRunStatusPill";
import WarningCallout from "@/v2/pages-shared/guardrails/WarningCallout";
import TrainingRunsList from "@/v2/pages-shared/guardrails/GuardrailModelPanel/TrainingRunsList";
import DeleteGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/DeleteGuardrailModelDialog";
import RetrainGuardrailModelDialog from "@/v2/pages-shared/guardrails/GuardrailModelPanel/RetrainGuardrailModelDialog";
import {
  GuardrailModelEditValues,
  guardrailModelEditSchema,
} from "@/v2/pages-shared/guardrails/GuardrailModelPanel/guardrailModelFormSchema";
import {
  formatAccuracy,
  getHoldoutAccuracy,
  isModelTraining,
  isModelUsable,
} from "@/lib/guardrail-models";
import {
  GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
  GUARDRAIL_MODEL_LOW_ACCURACY_THRESHOLD,
  GUARDRAIL_MODEL_POLL_INTERVAL,
  GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
  GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE,
  GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE,
} from "@/constants/guardrail-models";
import { GuardrailModel, GuardrailPolicy } from "@/types/guardrails";
import {
  GUARDRAILS_POLICY_PARAM,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";

const DOCS_URL = buildDocsUrl("/guardrails/guardrails");

type GuardrailModelPanelProps = {
  /** The row as the list has it; the panel reads the model by id while open, to follow its runs. */
  model: GuardrailModel;
  /** The workspace's policies, so the panel can name the ones whose rules use this model. */
  policies: GuardrailPolicy[];
  open: boolean;
  setOpen: (open: boolean) => void;
};

/**
 * A model: what it serves with, its training history and the policies that use it, with the
 * actions a model takes. The prompt and the description are edited in place; a new prompt applies
 * from the next check, with no retrain, and the panel says so.
 */
const GuardrailModelPanel: React.FunctionComponent<
  GuardrailModelPanelProps
> = ({ model: listedModel, policies, open, setOpen }) => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { toast } = useToast();
  const {
    permissions: { canConfigureWorkspaceSettings },
  } = usePermissions();

  const [isEditing, setIsEditing] = useState(false);
  const [openRetrain, setOpenRetrain] = useState(false);
  const [openCancel, setOpenCancel] = useState(false);
  const [openDelete, setOpenDelete] = useState(false);

  // Read by id while open, and asked after again while a run is in flight, so the status chip and
  // the serving run follow the training without a reload.
  const { data: fetchedModel } = useGuardrailModelById(
    { modelId: listedModel.id },
    {
      enabled: open,
      refetchInterval: (query) =>
        query.state.data && isModelTraining(query.state.data)
          ? GUARDRAIL_MODEL_POLL_INTERVAL
          : false,
    },
  );
  const model = fetchedModel ?? listedModel;

  const isTraining = isModelTraining(model);
  const isUsable = isModelUsable(model);
  // Trained, or training, on the prompt as it is: a model that has never been submitted has nothing to lose.
  const isTrainedOnPrompt = Boolean(model.latest_run);
  const usedBy = useMemo(
    () =>
      policies.filter((policy) =>
        policy.rules.some(
          (rule) =>
            "model_id" in rule.config && rule.config.model_id === model.id,
        ),
      ),
    [policies, model.id],
  );
  const accuracy = getHoldoutAccuracy(model.serving_run);
  const metrics = model.serving_run?.metadata?.metrics;

  const { mutateAsync: updateModel } = useGuardrailModelUpdateMutation();
  const { mutate: cancelRun, isPending: isCancelling } =
    useGuardrailTrainingRunCancelMutation();

  const form = useForm<GuardrailModelEditValues>({
    resolver: zodResolver(guardrailModelEditSchema),
    defaultValues: {
      description: model.description ?? "",
      prompt: model.config.prompt,
    },
  });
  const { reset } = form;

  useEffect(() => {
    if (!open) setIsEditing(false);
  }, [open]);

  // The form's values for the model as it is now, read through a ref so the reset below can stay
  // keyed on the id alone: a refetch of the same model must not wipe an edit.
  const modelRef = useRef(model);
  modelRef.current = model;
  const resetToModel = useCallback(() => {
    reset({
      description: modelRef.current.description ?? "",
      prompt: modelRef.current.config.prompt,
    });
  }, [reset]);

  // The panel is reused for whichever model the member opens next, so a draft never carries over
  // to another model.
  useEffect(() => {
    setIsEditing(false);
    resetToModel();
  }, [model.id, resetToModel]);

  const startEditing = useCallback(() => {
    resetToModel();
    setIsEditing(true);
  }, [resetToModel]);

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
          ? "The new prompt applies from the next check; no retrain is needed."
          : `"${model.name}" has been updated.`,
    });
  });

  const handleCancelRun = useCallback(() => {
    const run = model.latest_run;
    if (!run) return;

    cancelRun(
      { modelId: model.id, runId: run.id },
      {
        onSuccess: () =>
          toast({
            title: "Training cancelled",
            description: isUsable
              ? `"${model.name}" keeps serving its last completed run.`
              : `"${model.name}" has no completed run to serve with.`,
          }),
        onError: (error) =>
          toast({
            title: "Training could not be cancelled",
            description: getApiErrorMessage(error, "Failed to cancel the run"),
            variant: "destructive",
          }),
      },
    );
  }, [cancelRun, model, isUsable, toast]);

  const handleClose = useCallback(() => setOpen(false), [setOpen]);

  const canEdit = canConfigureWorkspaceSettings;

  return (
    <ResizableSidePanel
      panelId="guardrail-model-panel"
      entity="model"
      open={open}
      onClose={handleClose}
      initialWidth={0.45}
      minWidth={520}
      blockOverlayClose={isEditing && form.formState.isDirty}
      ignoreHotkeys={isEditing && form.formState.isDirty}
      header={
        <ResizableSidePanelTopBar
          variant="form"
          title={<span className="comet-body-s-accented">{model.name}</span>}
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
      <div className="flex size-full flex-col">
        <div className="flex-1 overflow-y-auto pb-6 pl-9 pr-4 pt-4">
          {/* Two facts side by side, since a model has no status of its own: whether a rule can
              use it, and what its latest run is doing. */}
          <div className="flex flex-wrap items-center gap-2">
            <ModelActiveTag model={model} size="md" />
            {model.latest_run && (
              <TrainingRunStatusPill run={model.latest_run} />
            )}
          </div>
          {!isUsable && (
            <Description className="mt-1 block">
              A rule can use the model once a training completes.
            </Description>
          )}

          <Separator className="my-4" />

          {isEditing ? (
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
                          A new prompt applies from the next check, with no
                          retrain; the next retrain trains on it.
                        </FormDescription>
                      )}
                      {isTrainedOnPrompt &&
                        field.value.trim() !== model.config.prompt && (
                          <WarningCallout>
                            This model was fine-tuned with its current prompt.
                            Judging with a different one can change how well it
                            performs; retrain on the new prompt to be sure of
                            it.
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
                        <span className="font-normal text-foreground">
                          (optional)
                        </span>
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
                    disabled={
                      form.formState.isSubmitting || !form.formState.isDirty
                    }
                  >
                    {form.formState.isSubmitting && (
                      <Spinner size="small" className="mr-2" />
                    )}
                    Save changes
                  </Button>
                </div>
              </form>
            </Form>
          ) : (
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
          )}

          <Separator className="my-4" />

          <h2 className="comet-title-xs">Serving run</h2>
          {model.serving_run ? (
            <>
              <div className="mt-2 grid grid-cols-2 gap-2">
                <StatCard>
                  <StatCard.Header>
                    <StatCard.Title icon={Database}>
                      Rows trained on
                    </StatCard.Title>
                  </StatCard.Header>
                  {metrics?.rows === undefined ? (
                    <StatCard.Value className="text-muted-slate">
                      Not reported
                    </StatCard.Value>
                  ) : (
                    <StatCard.Value>
                      {metrics.rows.toLocaleString()}
                    </StatCard.Value>
                  )}
                  {metrics?.rows_yes !== undefined && (
                    <StatCard.Caption>
                      {metrics.rows_yes.toLocaleString()} labelled yes
                    </StatCard.Caption>
                  )}
                </StatCard>
                <StatCard>
                  <StatCard.Header>
                    <StatCard.Title icon={Gauge}>
                      Held-out accuracy
                    </StatCard.Title>
                  </StatCard.Header>
                  {accuracy.measured ? (
                    <StatCard.Value>
                      {formatAccuracy(accuracy.value)}
                    </StatCard.Value>
                  ) : (
                    // Never a zero and never a blank: neither is what happened.
                    <StatCard.Value className="text-muted-slate">
                      Not measured
                    </StatCard.Value>
                  )}
                  {metrics?.baseline?.accuracy !== undefined && (
                    <StatCard.Caption>
                      {formatAccuracy(metrics.baseline.accuracy)} before
                      fine-tuning
                    </StatCard.Caption>
                  )}
                </StatCard>
                <StatCard>
                  <StatCard.Header>
                    <StatCard.Title icon={TrendingDown}>
                      Training loss
                    </StatCard.Title>
                  </StatCard.Header>
                  {metrics?.train_loss === undefined ? (
                    <StatCard.Value className="text-muted-slate">
                      Not reported
                    </StatCard.Value>
                  ) : (
                    <StatCard.Value>
                      {metrics.train_loss.toFixed(3)}
                    </StatCard.Value>
                  )}
                </StatCard>
              </div>
              {/* Ours, not the platform's: nothing gates a model on its metrics. */}
              {accuracy.measured && accuracy.isLow && (
                <WarningCallout className="mt-2">
                  We would not rely on this model in production. It scored{" "}
                  {formatAccuracy(accuracy.value)} on held-out data, at or below
                  the {formatAccuracy(GUARDRAIL_MODEL_LOW_ACCURACY_THRESHOLD)}{" "}
                  we treat as the point where a result stops being much better
                  than a coin flip. Nothing prevents you from using it.
                </WarningCallout>
              )}
            </>
          ) : (
            <Description className="mt-1 block">
              No training has completed yet.
            </Description>
          )}

          <Separator className="my-4" />

          <h2 className="comet-title-xs">Training runs</h2>
          {open && (
            <TrainingRunsList
              modelId={model.id}
              servingRunId={model.serving_run?.id}
            />
          )}

          <Separator className="my-4" />

          <h2 className="comet-title-xs">Used by</h2>
          {usedBy.length === 0 ? (
            <Description className="mt-1 block">
              No policy rule uses this model.
            </Description>
          ) : (
            <div className="mt-2 flex flex-wrap gap-1">
              {usedBy.map((policy) => (
                // Policies open in a panel rather than at a route of their own, so the link names
                // the policy in the URL and the Policies tab opens it on arrival.
                <Link
                  key={policy.id}
                  to="/$workspaceName/guardrails"
                  params={{ workspaceName }}
                  search={{
                    tab: GUARDRAILS_TABS.POLICIES,
                    [GUARDRAILS_POLICY_PARAM]: policy.id,
                  }}
                  className="max-w-full"
                >
                  <TooltipWrapper content={policy.name}>
                    <Tag
                      size="md"
                      variant="transparent"
                      className="flex items-center gap-1 hover:bg-primary-foreground hover:text-foreground active:bg-primary-100"
                    >
                      <ShieldCheck className="size-3.5 shrink-0 text-light-slate" />
                      <span className="comet-body-s truncate">
                        {policy.name}
                      </span>
                    </Tag>
                  </TooltipWrapper>
                </Link>
              ))}
            </div>
          )}

          <Separator className="my-4" />
          <div className="comet-body-xs flex flex-col gap-1 text-light-slate">
            <span>
              Created by {model.created_by} on {formatDate(model.created_at)}
            </span>
            <span>
              Last updated by {model.last_updated_by} on{" "}
              {formatDate(model.last_updated_at)}
            </span>
          </div>
        </div>

        {canEdit && (
          <div className="flex items-center justify-end gap-2 border-t py-4 pl-9 pr-4">
            {isTraining ? (
              <Button
                variant="outline"
                onClick={() => setOpenCancel(true)}
                disabled={isCancelling}
              >
                <XCircle className="mr-2 size-4" />
                Cancel training
              </Button>
            ) : (
              <Button variant="outline" onClick={() => setOpenRetrain(true)}>
                <RefreshCw className="mr-2 size-4" />
                Retrain
              </Button>
            )}
            {/* Refused by the backend while a rule names the model; said before the click. */}
            <TooltipWrapper
              content={
                usedBy.length > 0
                  ? GUARDRAIL_MODEL_USED_BY_POLICY_MESSAGE
                  : null
              }
            >
              <span>
                <Button
                  variant="destructive"
                  disabled={usedBy.length > 0}
                  onClick={() => setOpenDelete(true)}
                >
                  <Trash className="mr-2 size-4" />
                  Delete
                </Button>
              </span>
            </TooltipWrapper>
          </div>
        )}
      </div>

      <RetrainGuardrailModelDialog
        model={model}
        open={openRetrain}
        setOpen={setOpenRetrain}
      />
      <ConfirmDialog
        open={openCancel}
        setOpen={setOpenCancel}
        onConfirm={handleCancelRun}
        title="Cancel training"
        description={
          isUsable
            ? `The run in flight ends cancelled, and "${model.name}" keeps serving its last completed run. ${GUARDRAIL_MODEL_RUN_IN_FLIGHT_MESSAGE}`
            : `The run in flight ends cancelled, and "${model.name}" cannot be used in a rule until a new training completes.`
        }
        confirmText="Cancel training"
        cancelText="Keep training"
        confirmButtonVariant="destructive"
      />
      <DeleteGuardrailModelDialog
        model={model}
        open={openDelete}
        setOpen={setOpenDelete}
        onDeleted={handleClose}
      />
    </ResizableSidePanel>
  );
};

export default GuardrailModelPanel;
