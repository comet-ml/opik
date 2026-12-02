import React, { useCallback, useMemo } from "react";
import { Link } from "@tanstack/react-router";
import { ArrowUpRight, Plus } from "lucide-react";

import { Description } from "@/ui/description";
import { Label } from "@/ui/label";
import { ListAction } from "@/ui/list-action";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectSeparator,
  SelectTrigger,
  SelectValue,
} from "@/ui/select";
import { Tag } from "@/ui/tag";
import { FormErrorSkeleton } from "@/ui/form";
import { cn } from "@/lib/utils";
import useAppStore from "@/store/AppStore";
import useGuardrailModelsList from "@/api/guardrail-models/useGuardrailModelsList";
import { buildModelOptions } from "@/lib/guardrail-models";
import {
  GUARDRAILS_ACTION_PARAM,
  GUARDRAILS_CREATE_ACTION,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";

/** Every usable model of a workspace fits one page: models are few, and the picker is not paged. */
const MODELS_PAGE_SIZE = 1000;

type ClassifierModelSelectProps = {
  /** The model id stored on the rule. Empty means none is chosen yet. */
  value: string;
  error?: string;
  onChange: (value: string) => void;
};

/**
 * Which fine-tuned model a custom classifier rule runs: only the models with a completed training,
 * since saving a rule that names any other is refused. A model the rule already names that is not
 * among them stays in the list, marked, rather than being dropped: falling back silently would
 * overwrite the reference on the first save.
 */
const ClassifierModelSelect: React.FunctionComponent<
  ClassifierModelSelectProps
> = ({ value, error, onChange }) => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);

  const { data, isSuccess, refetch } = useGuardrailModelsList({
    workspaceName,
    usableOnly: true,
    page: 1,
    size: MODELS_PAGE_SIZE,
  });
  const models = useMemo(() => data?.content ?? [], [data?.content]);

  // Opening the list is when its freshness matters: it is the moment a member returns to after
  // fine-tuning a model in the tab this field sent them to.
  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (isOpen) refetch();
    },
    [refetch],
  );

  // `isSuccess` separates "this workspace has no usable model" from "the list has not answered";
  // only the first justifies calling the rule's model unavailable.
  const options = useMemo(
    () => buildModelOptions(models, value, isSuccess),
    [models, value, isSuccess],
  );
  // The prompt the check will ask, shown so a policy can be configured without opening the model.
  const selectedModel = useMemo(
    () => models.find((model) => model.id === value),
    [models, value],
  );
  const isUnavailable = Boolean(
    options.find((option) => option.value === value)?.unavailable,
  );

  return (
    <div className="grid w-full gap-1">
      <Label>Fine-tuned model</Label>
      <Select
        value={value}
        onValueChange={onChange}
        onOpenChange={handleOpenChange}
      >
        <SelectTrigger
          className={cn(
            (error || isUnavailable) &&
              "!border-destructive focus-visible:!border-destructive",
          )}
        >
          <SelectValue placeholder="Select a model" />
        </SelectTrigger>
        <SelectContent className="p-0">
          <div className="flex flex-col">
            <div className="flex-1 overflow-y-auto py-1">
              {options.length === 0 && (
                <div className="comet-body-s px-3 py-2 text-muted-slate">
                  No model has completed its training yet.
                </div>
              )}
              {options.map((option) => (
                <SelectItem key={option.value} value={option.value}>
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
            Asked as it is by this model. Edit it on the Models tab; the change
            applies to every rule that uses the model.
          </Description>
        </div>
      )}
      {error ? (
        <FormErrorSkeleton>{error}</FormErrorSkeleton>
      ) : isUnavailable ? (
        <FormErrorSkeleton>
          This model is gone or has no completed training; pick another one.
        </FormErrorSkeleton>
      ) : (
        <Description>
          The check asks the model&apos;s own prompt, set on the Models tab.
          Only models with a completed training are listed.
        </Description>
      )}
    </div>
  );
};

export default ClassifierModelSelect;
