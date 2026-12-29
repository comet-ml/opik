import React from "react";
import { UseFormReturn } from "react-hook-form";
import { Braces } from "lucide-react";

import { FormErrorSkeleton, FormField, FormItem, FormMessage } from "@/ui/form";
import IconTag from "@/shared/IconTag/IconTag";
import { EvaluationRuleFormType } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import { EXAMPLE_VARIABLE } from "@/v2/pages-shared/automations/RuleEditorPanel/constants";
import { VariableHint } from "@/v2/pages-shared/automations/RuleEditorPanel/PromptSectionHeader";
import RuleEditorCard from "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorCard";
import JudgePromptInput from "@/v2/pages-shared/automations/RuleEditorPanel/JudgePromptInput";
import { RuleSampleData } from "@/v2/pages-shared/automations/RuleEditorPanel/useRuleSampleData";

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
              <div className="comet-body-xs flex flex-1 items-center gap-1.5">
                <IconTag icon={Braces} className="bg-emerald-300" />
                <span>Data to judge</span>
                <div className="flex-1" />
                <VariableHint />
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
