import React, { useRef } from "react";
import { UseFormReturn } from "react-hook-form";
import { Text } from "lucide-react";
import get from "lodash/get";

import { FormErrorSkeleton, FormField, FormItem } from "@/ui/form";
import { Description } from "@/ui/description";
import { EvaluationRuleFormType } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import RuleContentCard from "@/v2/pages-shared/automations/RuleEditorPanel/RuleContentCard";
import JudgePromptToolbar from "@/v2/pages-shared/automations/RuleEditorPanel/JudgePromptToolbar";
import JudgePromptInput from "@/v2/pages-shared/automations/RuleEditorPanel/JudgePromptInput";
import DataToJudgeField from "@/v2/pages-shared/automations/RuleEditorPanel/DataToJudgeField";
import { PromptVariableEditorHandle } from "@/v2/pages-shared/llm/PromptVariableEditor/PromptVariableEditor";
import useRuleSampleData from "@/v2/pages-shared/automations/RuleEditorPanel/useRuleSampleData";
import {
  getRecordErrorKeys,
  hasInstructionsOnlyInData,
  PromptMergeInfo,
} from "@/v2/pages-shared/automations/RuleEditorPanel/helpers";
import RuleEditorNotice from "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorNotice";
import useRuleTemplatePicker, {
  RuleTemplateActions,
} from "@/v2/pages-shared/automations/RuleEditorPanel/useRuleTemplatePicker";
import { EVALUATORS_RULE_SCOPE } from "@/types/automations";

type JudgePromptFieldProps = {
  form: UseFormReturn<EvaluationRuleFormType>;
  templateActions: RuleTemplateActions;
  mergeInfo?: PromptMergeInfo | null;
  datasetColumnNames?: string[];
};

const getVariableErrors = (form: UseFormReturn<EvaluationRuleFormType>) =>
  getRecordErrorKeys(form.formState.errors, [
    "llmJudgeDetails",
    "variables",
  ]).map(
    (variable) =>
      `Unknown variable {{${variable}}}. Use a path that starts with input, output or metadata, for example {{input.question}}.`,
  );

const JudgePromptField: React.FC<JudgePromptFieldProps> = ({
  form,
  templateActions,
  mergeInfo,
  datasetColumnNames,
}) => {
  const editorRef = useRef<PromptVariableEditorHandle>(null);
  const scope = form.watch("scope");
  const messages = form.watch("llmJudgeDetails.messages");
  const hasDataToJudge = messages.length > 1;
  const picker = useRuleTemplatePicker(form, templateActions, () =>
    editorRef.current?.focusAtEnd(),
  );
  const modelError: string | undefined = get(form.formState.errors, [
    "llmJudgeDetails",
    "model",
    "message",
  ]);
  const startError: string | undefined = picker.showTemplates
    ? get(form.formState.errors, [
        "llmJudgeDetails",
        "messages",
        0,
        "content",
        "message",
      ])
    : undefined;
  const sampleData = useRuleSampleData(
    form.watch("projectIds")[0] ?? "",
    scope,
    false,
    datasetColumnNames,
  );
  const mergeNotice = [
    mergeInfo?.mergedMessageCount &&
      `LLM-as-a-Judge keeps the instructions apart from the data to judge. When you save, the ${mergeInfo.mergedMessageCount} messages of this evaluator will be combined: system messages into the instructions, the others into the data to judge.`,
    mergeInfo?.hasSystemMedia &&
      "Media in the system message was removed because it was never sent to the model.",
  ]
    .filter(Boolean)
    .join(" ");

  return (
    <>
      <div className="flex flex-1 flex-col gap-1">
        {mergeNotice && !picker.showTemplates && (
          <RuleEditorNotice>
            <span>{mergeNotice}</span>
          </RuleEditorNotice>
        )}
        {!picker.showTemplates && hasInstructionsOnlyInData(messages) && (
          <RuleEditorNotice>
            <span data-testid="rule-move-instructions-notice">
              {`Data to judge seems to contain instructions. Move them into Instructions: they are the same for every ${scope}, and some LLM gateways block instructions sent with the data.`}
            </span>
          </RuleEditorNotice>
        )}
        <RuleContentCard
          picker={picker}
          contentLabel="Instructions"
          contentIcon={Text}
          contentIconClassName="bg-[var(--rule-icon-llm-judge)]"
          blankDescription="Write your own instructions from scratch."
          headerEnd={<JudgePromptToolbar form={form} />}
          hasError={Boolean(modelError)}
        >
          <FormField
            control={form.control}
            name="llmJudgeDetails.messages.0.content"
            render={({ field }) => (
              <FormItem
                className="flex flex-1 flex-col gap-0"
                data-testid="rule-instructions"
              >
                <JudgePromptInput
                  value={field.value}
                  onChange={field.onChange}
                  onBlur={field.onBlur}
                  sampleData={sampleData}
                  editorRef={editorRef}
                  showMedia={false}
                  placeholder="Write the instructions for the judge..."
                  className="min-h-56"
                />
              </FormItem>
            )}
          />
        </RuleContentCard>
        {!picker.showTemplates && (
          <Description className="px-0.5">
            {`Instructions shared by every ${scope}: what the judge checks and how it scores.`}
          </Description>
        )}
        {startError && <FormErrorSkeleton>{startError}</FormErrorSkeleton>}
        {modelError && <FormErrorSkeleton>{modelError}</FormErrorSkeleton>}
      </div>
      {hasDataToJudge && (
        <DataToJudgeField
          form={form}
          name="llmJudgeDetails.messages.1.content"
          sampleData={sampleData}
          showMedia={scope !== EVALUATORS_RULE_SCOPE.thread}
          errors={getVariableErrors(form)}
        />
      )}
    </>
  );
};

export default JudgePromptField;
