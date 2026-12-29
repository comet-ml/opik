import React from "react";
import { UseFormReturn } from "react-hook-form";
import { CircleHelp } from "lucide-react";
import get from "lodash/get";

import { FormErrorSkeleton } from "@/ui/form";
import { Description } from "@/ui/description";
import { EvaluationRuleFormType } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import DecisionModelQuestions from "@/v2/pages-shared/automations/RuleEditorPanel/DecisionModelQuestions";
import { DecisionModelSelect } from "@/v2/pages-shared/automations/RuleEditorPanel/DecisionModelPromptField";
import RuleContentCard from "@/v2/pages-shared/automations/RuleEditorPanel/RuleContentCard";
import useRuleTemplatePicker, {
  RuleTemplateActions,
} from "@/v2/pages-shared/automations/RuleEditorPanel/useRuleTemplatePicker";

type DecisionModelQuestionsFieldProps = {
  form: UseFormReturn<EvaluationRuleFormType>;
  templateActions: RuleTemplateActions;
};

const DecisionModelQuestionsField: React.FC<
  DecisionModelQuestionsFieldProps
> = ({ form, templateActions }) => {
  const picker = useRuleTemplatePicker(form, templateActions);
  const scope = form.watch("scope");
  const startError = get(form.formState.errors, [
    "llmJudgeDetails",
    "messages",
    0,
    "content",
    "message",
  ]);

  return (
    <div className="flex flex-col gap-1">
      <RuleContentCard
        picker={picker}
        contentLabel="Questions"
        contentIcon={CircleHelp}
        contentIconClassName="bg-[var(--rule-icon-decision-model)]"
        blankDescription="Write your own questions from scratch."
        headerEnd={<DecisionModelSelect form={form} />}
        className="flex-none"
      >
        <DecisionModelQuestions form={form} />
      </RuleContentCard>
      {!picker.showTemplates && (
        <Description className="px-0.5">
          {`Questions shared by every ${scope}: the decision model answers each one with yes or no, and each question is one score.`}
        </Description>
      )}
      {picker.showTemplates && startError && (
        <FormErrorSkeleton>{startError}</FormErrorSkeleton>
      )}
    </div>
  );
};

export default DecisionModelQuestionsField;
