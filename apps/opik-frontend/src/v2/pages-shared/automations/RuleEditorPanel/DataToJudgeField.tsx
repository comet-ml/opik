import React from "react";
import { UseFormReturn } from "react-hook-form";
import { Braces } from "lucide-react";

import { FormErrorSkeleton, FormField, FormItem, FormMessage } from "@/ui/form";
import { Description } from "@/ui/description";
import { Tag } from "@/ui/tag";
import IconTag from "@/shared/IconTag/IconTag";
import { EVALUATORS_RULE_SCOPE } from "@/types/automations";
import { EvaluationRuleFormType } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import RuleEditorCard from "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorCard";
import JudgePromptInput from "@/v2/pages-shared/automations/RuleEditorPanel/JudgePromptInput";
import { RuleSampleData } from "@/v2/pages-shared/automations/RuleEditorPanel/useRuleSampleData";

const EXAMPLE_VARIABLE: Record<EVALUATORS_RULE_SCOPE, string> = {
  [EVALUATORS_RULE_SCOPE.trace]: "{{input}}",
  [EVALUATORS_RULE_SCOPE.span]: "{{input}}",
  [EVALUATORS_RULE_SCOPE.thread]: "{{context}}",
};

type DataToJudgeFieldProps = {
  form: UseFormReturn<EvaluationRuleFormType>;
  name:
    | "llmJudgeDetails.messages.0.content"
    | "llmJudgeDetails.messages.1.content";
  sampleData: RuleSampleData | null;
  showMedia: boolean;
  errors: string[];
};

const DataToJudgeField: React.FC<DataToJudgeFieldProps> = ({
  form,
  name,
  sampleData,
  showMedia,
  errors,
}) => {
  const scope = form.watch("scope");
  const exampleVariable = EXAMPLE_VARIABLE[scope];

  return (
    <FormField
      control={form.control}
      name={name}
      render={({ field, fieldState }) => (
        <FormItem
          className="flex flex-col gap-1"
          data-testid="rule-data-to-judge"
        >
          <RuleEditorCard
            className="flex-none"
            hasError={Boolean(fieldState.error) || errors.length > 0}
            header={
              <div className="comet-body-xs flex items-center gap-1.5">
                <IconTag icon={Braces} className="bg-emerald-300" />
                <span>Data to judge</span>
              </div>
            }
          >
            <JudgePromptInput
              value={field.value}
              onChange={field.onChange}
              onBlur={field.onBlur}
              sampleData={sampleData}
              showMedia={showMedia}
              placeholder={`Add the data to judge, for example ${exampleVariable}...`}
              className="min-h-32"
            />
          </RuleEditorCard>
          <Description className="px-0.5">
            <span>{`The data of the ${scope} being scored, which changes with every ${scope}. Type`}</span>{" "}
            <Tag variant="green" className="px-1 align-top font-mono">
              {"{{"}
            </Tag>{" "}
            <span>to insert variables, such as</span>{" "}
            <Tag variant="green" className="px-1 align-top font-mono">
              {exampleVariable}
            </Tag>
            <span>. Keep instructions out of it: they go above.</span>
          </Description>
          <FormMessage />
          {errors.map((message) => (
            <FormErrorSkeleton key={message}>{message}</FormErrorSkeleton>
          ))}
        </FormItem>
      )}
    />
  );
};

export default DataToJudgeField;
