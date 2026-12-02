import React, { useEffect, useMemo, useRef, useState } from "react";
import { X } from "lucide-react";
import { CheckedState } from "@radix-ui/react-checkbox";

import { Checkbox } from "@/ui/checkbox";
import { Description } from "@/ui/description";
import { Label } from "@/ui/label";
import { RadioGroup, RadioGroupItem } from "@/ui/radio-group";
import { Switch } from "@/ui/switch";
import { Tag } from "@/ui/tag";
import { TEXT_AREA_CLASSES, Textarea } from "@/ui/textarea";
import { FormErrorSkeleton } from "@/ui/form";
import { cn } from "@/lib/utils";
import { FORM_ERROR_FIELD_CLASS } from "@/constants/forms";
import { GuardrailPolicyRuleType } from "@/types/guardrails";
import {
  GuardrailRuleTypeDescriptionMap,
  GuardrailRuleTypeIconMap,
  GuardrailRuleTypeLabelMap,
  PIIEntitiesLabelMap,
  POLICY_PII_ENTITIES,
} from "@/constants/guardrails";
import { GUARDRAIL_MODEL_PROMPT_MAX_LENGTH } from "@/constants/guardrail-models";
import ClassifierModelSelect from "@/v2/pages-shared/guardrails/RuleConfig/ClassifierModelSelect";
import { CUSTOM_CLASSIFIER_MODE } from "@/v2/pages-shared/guardrails/GuardrailPolicyPanel/rulesState";

/** Widened so an entity stored through the API but absent from the offered list can be labelled. */
const PII_ENTITY_LABELS: Record<string, string> = PIIEntitiesLabelMap;

type PIIEntitiesProps = {
  value: string[];
  error?: string;
  onChange: (v: string[]) => void;
};

const PIIEntities: React.FC<PIIEntitiesProps> = ({
  value,
  error,
  onChange,
}) => {
  const onCheckedChange = (checked: CheckedState, entity: string) => {
    onChange(
      checked ? [...value, entity] : value.filter((item) => item !== entity),
    );
  };

  // A policy written through the API can name a class the form does not offer. Those extras are
  // appended so editing such a policy does not silently drop them on save.
  const entities = useMemo(() => {
    const offered: string[] = POLICY_PII_ENTITIES;
    return [...offered, ...value.filter((entity) => !offered.includes(entity))];
  }, [value]);

  return (
    <div className="grid w-full gap-1.5">
      <Label>Personal data to detect</Label>
      <div className="grid grid-cols-2 gap-x-4">
        {entities.map((entity) => (
          <Label
            key={entity}
            className="flex h-8 cursor-pointer items-center gap-2 font-normal"
          >
            <Checkbox
              checked={value.includes(entity)}
              onCheckedChange={(checked) => onCheckedChange(checked, entity)}
            />
            <span className="comet-body-s truncate">
              {PII_ENTITY_LABELS[entity] ?? entity}
            </span>
          </Label>
        ))}
      </div>
      {error && <FormErrorSkeleton>{error}</FormErrorSkeleton>}
    </div>
  );
};

type TopicsListProps = {
  id: string;
  value: string[];
  label: string;
  hint: string;
  error?: string;
  onChange: (v: string[]) => void;
};

/**
 * Topics typed with a comma after them show as boxes, and the text after the last comma is the topic being typed. The
 * form gets them all, the one being typed last, so it is checked and saved like the others.
 */
const TopicsList: React.FC<TopicsListProps> = ({
  id,
  value,
  label,
  hint,
  error,
  onChange,
}) => {
  const [draft, setDraft] = useState("");
  const inputRef = useRef<HTMLInputElement | null>(null);
  const hasDraft = draft !== "" && value.at(-1) === draft;
  const topics = hasDraft ? value.slice(0, -1) : value;

  // A value set from outside, such as a reset, no longer ends with the topic being typed.
  useEffect(() => {
    if (draft !== "" && value.at(-1) !== draft) setDraft("");
  }, [draft, value]);

  const update = (nextTopics: string[], nextDraft: string) => {
    setDraft(nextDraft);
    onChange(nextDraft ? [...nextTopics, nextDraft] : nextTopics);
  };

  const commitDraft = () => {
    if (!hasDraft) return;
    const topic = draft.trim();
    update(topic ? [...topics, topic] : topics, "");
  };

  const handleChange = (text: string) => {
    const parts = text.split(",");
    const typed = parts
      .slice(0, -1)
      .map((topic) => topic.trim())
      .filter(Boolean);
    // Spaces inside a topic are kept; one before it, typed after the comma, is not.
    update([...topics, ...typed], parts[parts.length - 1].trimStart());
  };

  const handleKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
    if (event.key === "Enter") {
      event.preventDefault();
      commitDraft();
    } else if (event.key === "Backspace" && !hasDraft && topics.length) {
      // Back into the last topic, to edit it.
      event.preventDefault();
      update(topics.slice(0, -1), topics[topics.length - 1]);
    }
  };

  return (
    <div className="grid w-full gap-1">
      <Label htmlFor={id}>
        {label} <span className="font-normal text-foreground">(optional)</span>
      </Label>
      <div
        className={cn(
          TEXT_AREA_CLASSES,
          "min-h-[70px] cursor-text flex-wrap content-start gap-1 focus-within:border-primary",
          error && FORM_ERROR_FIELD_CLASS,
        )}
        onClick={() => inputRef.current?.focus()}
      >
        {topics.map((topic, index) => (
          <Tag
            key={`${index}-${topic}`}
            variant="gray"
            className="inline-flex max-w-full items-center gap-1"
          >
            <span className="truncate">{topic}</span>
            <button
              type="button"
              aria-label={`Remove ${topic}`}
              className="shrink-0 text-light-slate hover:text-foreground"
              onClick={() =>
                update(
                  topics.filter((_, i) => i !== index),
                  hasDraft ? draft : "",
                )
              }
            >
              <X className="size-3" />
            </button>
          </Tag>
        ))}
        <input
          id={id}
          ref={inputRef}
          value={hasDraft ? draft : ""}
          placeholder={topics.length ? "" : "Topic 1, topic 2..."}
          onChange={(event) => handleChange(event.target.value)}
          onKeyDown={handleKeyDown}
          onBlur={commitDraft}
          className="h-5 min-w-[120px] flex-1 bg-transparent outline-none placeholder:text-light-slate disabled:cursor-not-allowed"
        />
      </div>
      {error ? (
        <FormErrorSkeleton>{error}</FormErrorSkeleton>
      ) : (
        <Description>
          {hint} Press Enter or type a comma to add a topic.
        </Description>
      )}
    </div>
  );
};

type CustomClassifierProps = {
  mode: CUSTOM_CLASSIFIER_MODE;
  prompt: string;
  modelId: string;
  promptError?: string;
  modelError?: string;
  /**
   * Whether the deployment fine-tunes models; undefined while the toggles have not answered. Off, the
   * rule is a prompt and nothing else, and a stored model rule is edited as a prompt rule.
   */
  fineTuningEnabled: boolean | undefined;
  onModeChange: (mode: CUSTOM_CLASSIFIER_MODE) => void;
  onPromptChange: (prompt: string) => void;
  onModelChange: (modelId: string) => void;
};

const JUDGES: {
  value: CUSTOM_CLASSIFIER_MODE;
  label: string;
  description: string;
}[] = [
  {
    value: CUSTOM_CLASSIFIER_MODE.PROMPT,
    label: "Opik's model",
    description:
      "Asks your prompt as a yes/no question, with no training. Ready as soon as the policy is saved.",
  },
  {
    value: CUSTOM_CLASSIFIER_MODE.MODEL,
    label: "A fine-tuned model",
    description:
      "A model fine-tuned on your own labelled examples, asked with its prompt. Pick one, or fine-tune one on the Models tab.",
  },
];

/**
 * The custom classifier rule: what the check should flag, and which model judges it. The rule
 * holds exactly one of a prompt and a model id, so the fields swap with the choice, but what was
 * typed for the other is kept until the policy is saved.
 */
const CustomClassifier: React.FC<CustomClassifierProps> = ({
  mode,
  prompt,
  modelId,
  promptError,
  modelError,
  fineTuningEnabled,
  onModeChange,
  onPromptChange,
  onModelChange,
}) => {
  // What the form sends follows the mode, so the mode follows what the member can see: with
  // fine-tuning off, a model rule becomes a prompt rule they have to fill in.
  useEffect(() => {
    if (fineTuningEnabled === false && mode === CUSTOM_CLASSIFIER_MODE.MODEL) {
      onModeChange(CUSTOM_CLASSIFIER_MODE.PROMPT);
    }
  }, [fineTuningEnabled, mode, onModeChange]);

  const isModel =
    fineTuningEnabled !== false && mode === CUSTOM_CLASSIFIER_MODE.MODEL;

  return (
    <>
      {fineTuningEnabled === true && (
        <div className="grid w-full gap-1.5">
          <Label>Judged by</Label>
          {/* Radios rather than a segmented control: each choice carries what it costs, and both
              being visible at once is what makes the choice obvious. */}
          <RadioGroup
            value={mode}
            onValueChange={(value) =>
              onModeChange(value as CUSTOM_CLASSIFIER_MODE)
            }
          >
            {JUDGES.map(({ value, label, description }) => (
              <Label
                key={value}
                className="flex cursor-pointer items-start gap-2 font-normal"
              >
                <RadioGroupItem value={value} className="mt-0.5" />
                <div>
                  <div className="comet-body-s-accented text-foreground">
                    {label}
                  </div>
                  <Description>{description}</Description>
                </div>
              </Label>
            ))}
          </RadioGroup>
        </div>
      )}
      {isModel ? (
        <ClassifierModelSelect
          value={modelId}
          error={modelError}
          onChange={onModelChange}
        />
      ) : (
        <div className="grid w-full gap-1">
          <Label htmlFor="custom-classifier-prompt">What to flag</Label>
          <Textarea
            id="custom-classifier-prompt"
            value={prompt}
            placeholder="e.g. Does the text promise a refund or a discount the company does not offer?"
            className={cn(
              "min-h-20 text-sm",
              promptError && FORM_ERROR_FIELD_CLASS,
            )}
            maxLength={GUARDRAIL_MODEL_PROMPT_MAX_LENGTH}
            onChange={(event) => onPromptChange(event.target.value)}
          />
          {promptError ? (
            <FormErrorSkeleton>{promptError}</FormErrorSkeleton>
          ) : (
            <Description>
              Asked as a yes/no question about the text; yes fails the check.
              Examples are welcome.
            </Description>
          )}
        </div>
      )}
    </>
  );
};

type RuleConfigComponents = {
  PIIEntities: typeof PIIEntities;
  TopicsList: typeof TopicsList;
  CustomClassifier: typeof CustomClassifier;
};

type RuleConfigProps = {
  type: GuardrailPolicyRuleType;
  enabled: boolean;
  toggleEnabled: () => void;
  className?: string;
  children?: React.ReactNode;
};

// Validation messages belong to the individual controls, not here: each control above takes its
// own `error`, so a message renders against the field it is about.
const RuleConfig: RuleConfigComponents & React.FC<RuleConfigProps> = ({
  type,
  enabled,
  toggleEnabled,
  className,
  children,
}) => {
  const Icon = GuardrailRuleTypeIconMap[type];

  return (
    <div className={cn("py-2.5", enabled && children && "pb-4", className)}>
      <div className="flex items-center justify-between gap-4">
        <div className="flex min-w-0 items-center gap-1.5">
          <Icon className="size-3.5 shrink-0 text-light-slate" />
          <Label>{GuardrailRuleTypeLabelMap[type]}</Label>
        </div>
        <Switch
          size="sm"
          className="shrink-0"
          checked={enabled}
          onCheckedChange={toggleEnabled}
        />
      </div>
      <Description className="mt-0.5 block">
        {GuardrailRuleTypeDescriptionMap[type]}
      </Description>
      {enabled && children && <div className="mt-3 space-y-4">{children}</div>}
    </div>
  );
};

RuleConfig.PIIEntities = PIIEntities;
RuleConfig.TopicsList = TopicsList;
RuleConfig.CustomClassifier = CustomClassifier;

export default RuleConfig;
