import React, { useCallback, useId, useMemo } from "react";
import { Link } from "@tanstack/react-router";
import { HttpStatusCode } from "axios";
import get from "lodash/get";
import { ArrowUpRight, Plus } from "lucide-react";

import OpikIcon from "@/icons/integrations/opik.svg?react";
import { Description } from "@/ui/description";
import { Label } from "@/ui/label";
import { ListAction } from "@/ui/list-action";
import {
  Select,
  SelectContent,
  SelectGroup,
  SelectItem,
  SelectLabel,
  SelectSeparator,
  SelectTrigger,
  SelectValue,
} from "@/ui/select";
import { Tag } from "@/ui/tag";
import { FormErrorSkeleton } from "@/ui/form";
import { cn } from "@/lib/utils";
import { FORM_ERROR_FIELD_CLASS } from "@/constants/forms";
import useAppStore from "@/store/AppStore";
import useGuardrailModelsList from "@/api/guardrail-models/useGuardrailModelsList";
import useGuardrailModelById from "@/api/guardrail-models/useGuardrailModelById";
import { buildModelOptions } from "@/lib/guardrail-models";
import {
  GUARDRAILS_ACTION_PARAM,
  GUARDRAILS_CREATE_ACTION,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";

const MODELS_PAGE_SIZE = 1000;
// Model ids are UUIDs, so this never names a fine-tuned model; the rule stores it as no model id.
const OPIK_MODEL_VALUE = "opik";

type ClassifierModelSelectProps = {
  value: string;
  onChange: (value: string) => void;
};

const ClassifierModelSelect: React.FunctionComponent<
  ClassifierModelSelectProps
> = ({ value, onChange }) => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);

  const triggerId = useId();
  const { data, isPending, isError, isSuccess, refetch } =
    useGuardrailModelsList({
      workspaceName,
      usableOnly: true,
      page: 1,
      size: MODELS_PAGE_SIZE,
    });
  const models = useMemo(() => data?.content ?? [], [data?.content]);

  // A rule's model missing from the ready ones is looked up by id, to name it or to say it is gone.
  const isSavedModelListed = models.some((model) => model.id === value);
  const { data: savedModel, error: savedModelError } = useGuardrailModelById(
    { modelId: value },
    {
      enabled: Boolean(value) && isSuccess && !isSavedModelListed,
      retry: false,
    },
  );
  const isSavedModelDeleted =
    get(savedModelError, ["response", "status"]) === HttpStatusCode.NotFound;
  const savedModelLabel =
    savedModel?.name ?? (isSavedModelDeleted ? "Deleted model" : undefined);

  // Refetched on open: members come back here after fine-tuning a model in another tab.
  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (isOpen) refetch();
    },
    [refetch],
  );

  // `isSuccess` separates "this workspace has no usable model" from "the list has not answered";
  // only the first justifies calling the rule's model unavailable.
  const options = useMemo(
    () => buildModelOptions(models, value, isSuccess, savedModelLabel),
    [models, value, isSuccess, savedModelLabel],
  );
  const selectedModel = models.find((model) => model.id === value);
  const isUnavailable = Boolean(
    options.find((option) => option.value === value)?.unavailable,
  );

  return (
    <div className="grid w-full gap-1">
      <Label htmlFor={triggerId}>Model</Label>
      <Select
        value={value || OPIK_MODEL_VALUE}
        onValueChange={(next) =>
          onChange(next === OPIK_MODEL_VALUE ? "" : next)
        }
        onOpenChange={handleOpenChange}
      >
        <SelectTrigger
          id={triggerId}
          className={cn(isUnavailable && FORM_ERROR_FIELD_CLASS)}
        >
          <SelectValue />
        </SelectTrigger>
        <SelectContent className="p-0">
          <div className="flex flex-col">
            <div className="flex-1 overflow-y-auto py-1">
              <SelectItem
                value={OPIK_MODEL_VALUE}
                className="h-8 justify-center"
              >
                <div className="flex items-center gap-2">
                  <OpikIcon className="size-4 shrink-0" />
                  <span>Opik&apos;s model</span>
                </div>
              </SelectItem>
              <SelectSeparator />
              <SelectGroup>
                <SelectLabel className="h-8">Fine-tuned models</SelectLabel>
                {isPending ? (
                  <div className="comet-body-s flex h-8 items-center px-3 text-muted-slate">
                    Loading models…
                  </div>
                ) : isError ? (
                  <div className="comet-body-s flex h-8 items-center gap-1 px-3 text-muted-slate">
                    Models could not be loaded.
                    <button
                      type="button"
                      className="text-primary hover:underline"
                      onClick={() => refetch()}
                    >
                      Try again
                    </button>
                  </div>
                ) : (
                  options.length === 0 && (
                    <div className="comet-body-s flex h-8 items-center px-3 text-muted-slate">
                      None has finished training yet.
                    </div>
                  )
                )}
                {options.map((option) => (
                  <SelectItem
                    key={option.value}
                    value={option.value}
                    className="h-8 justify-center"
                  >
                    <div className="flex items-center gap-2">
                      <span className="truncate">{option.label}</span>
                      {option.unavailable && (
                        <Tag size="sm" variant="red">
                          Unavailable
                        </Tag>
                      )}
                    </div>
                  </SelectItem>
                ))}
              </SelectGroup>
            </div>
            <SelectSeparator />
            {/* A new browser tab: the policy being edited here is unsaved, and fine-tuning a model
                is a detour. The list refetches when it is opened again. */}
            <ListAction asChild>
              <Link
                to="/$workspaceName/guardrails"
                params={{ workspaceName }}
                search={{
                  tab: GUARDRAILS_TABS.MODELS,
                  [GUARDRAILS_ACTION_PARAM]: GUARDRAILS_CREATE_ACTION,
                }}
                target="_blank"
                rel="noopener noreferrer"
              >
                <Plus className="size-3.5 shrink-0" />
                <span className="flex-1 text-left">Fine-tune a model</span>
                <ArrowUpRight className="size-3.5 shrink-0" />
              </Link>
            </ListAction>
          </div>
        </SelectContent>
      </Select>
      {selectedModel && (
        <div className="rounded-md border border-border bg-primary-foreground px-3 py-2">
          <div className="comet-body-xs-accented text-light-slate">
            The model&apos;s prompt
          </div>
          <p className="comet-body-s mt-1 whitespace-pre-wrap break-words text-foreground">
            {selectedModel.config.prompt}
          </p>
          <Description className="mt-1 block">
            Edit it on the Models tab; the change applies to every rule that
            uses the model.
          </Description>
        </div>
      )}
      {isUnavailable && (
        <FormErrorSkeleton>
          {savedModel
            ? "This model has no completed run; pick another one."
            : isSavedModelDeleted
              ? "This model was deleted; pick another one."
              : "This model is not available; pick another one."}
        </FormErrorSkeleton>
      )}
    </div>
  );
};

export default ClassifierModelSelect;
