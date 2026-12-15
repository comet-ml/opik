import React, { useRef } from "react";
import { UseFormReturn } from "react-hook-form";
import { Braces, Text } from "lucide-react";
import get from "lodash/get";

import { FormErrorSkeleton, FormField, FormItem } from "@/ui/form";
import { EvaluationRuleFormType } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import RuleContentCard from "@/v2/pages-shared/automations/RuleEditorPanel/RuleContentCard";
import JudgePromptToolbar from "@/v2/pages-shared/automations/RuleEditorPanel/JudgePromptToolbar";
import JudgePromptInput from "@/v2/pages-shared/automations/RuleEditorPanel/JudgePromptInput";
import { EXAMPLE_VARIABLE } from "@/v2/pages-shared/automations/RuleEditorPanel/constants";
import PromptSectionHeader, {
  VariableHint,
} from "@/v2/pages-shared/automations/RuleEditorPanel/PromptSectionHeader";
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
import { cn } from "@/lib/utils";
import {
  ResizableHandle,
  ResizablePanel,
  ResizablePanelGroup,
} from "@/ui/resizable";

const INSTRUCTIONS_ICON_CLASS = "bg-[var(--rule-icon-llm-judge)]";
const ERROR_OUTLINE_WITHOUT_TOP_CLASS =
  "shadow-[inset_1px_0_0_hsl(var(--destructive)),inset_-1px_0_0_hsl(var(--destructive)),inset_0_-1px_0_hsl(var(--destructive))]";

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
  const dataContentError: string | undefined = get(form.formState.errors, [
    "llmJudgeDetails",
    "messages",
    1,
    "content",
    "message",
  ]);
  const dataErrors = [dataContentError, ...getVariableErrors(form)].filter(
    (error): error is string => Boolean(error),
  );
  const hasDataError = dataErrors.length > 0;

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
          contentLabel="Prompt"
          contentIcon={Text}
          contentIconClassName={INSTRUCTIONS_ICON_CLASS}
          blankDescription="Write your own instructions from scratch."
          headerEnd={<JudgePromptToolbar form={form} />}
          hasError={Boolean(modelError)}
        >
          <ResizablePanelGroup
            direction="vertical"
            autoSaveId="online-evaluation-rule-editor-prompt"
            className="min-h-80 flex-1"
          >
            <ResizablePanel
              id="rule-editor-instructions"
              defaultSize={70}
              minSize={20}
              className="flex flex-col"
            >
              <PromptSectionHeader
                icon={Text}
                iconClassName={INSTRUCTIONS_ICON_CLASS}
                label="Instructions"
              />
              <FormField
                control={form.control}
                name="llmJudgeDetails.messages.0.content"
                render={({ field }) => (
                  <FormItem
                    className="flex min-h-0 flex-1 flex-col gap-0"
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
                      className="min-h-0 overflow-y-auto pt-0"
                    />
                  </FormItem>
                )}
              />
            </ResizablePanel>
            <ResizableHandle
              className={cn(
                "after:h-3 focus-visible:bg-primary focus-visible:ring-0 focus-visible:ring-offset-0 data-[resize-handle-state=drag]:bg-primary data-[resize-handle-state=hover]:bg-primary",
                hasDataError && "bg-destructive",
              )}
            />
            <ResizablePanel
              id="rule-editor-data-to-judge"
              defaultSize={30}
              minSize={15}
              className={cn(
                "flex flex-col",
                hasDataError && ERROR_OUTLINE_WITHOUT_TOP_CLASS,
              )}
            >
              <PromptSectionHeader
                icon={Braces}
                iconClassName="bg-emerald-300"
                label="Data to judge"
                end={<VariableHint />}
                hasError={hasDataError}
              />
              <FormField
                control={form.control}
                name="llmJudgeDetails.messages.1.content"
                render={({ field }) => (
                  <FormItem
                    className="flex min-h-0 flex-1 flex-col gap-0"
                    data-testid="rule-data-to-judge"
                  >
                    <JudgePromptInput
                      value={field.value}
                      onChange={field.onChange}
                      onBlur={field.onBlur}
                      sampleData={sampleData}
                      showMedia={scope !== EVALUATORS_RULE_SCOPE.thread}
                      placeholder={`Add the data to judge, for example ${EXAMPLE_VARIABLE[scope]}...`}
                      className="min-h-0 overflow-y-auto pt-0"
                    />
                  </FormItem>
                )}
              />
              {hasDataError && (
                <div className="flex flex-col gap-0.5 px-3 pb-2">
                  {dataErrors.map((error) => (
                    <FormErrorSkeleton
                      key={error}
                      className="comet-body-xs px-0"
                    >
                      {error}
                    </FormErrorSkeleton>
                  ))}
                </div>
              )}
            </ResizablePanel>
          </ResizablePanelGroup>
        </RuleContentCard>
        {[startError, modelError].map(
          (error) =>
            error && <FormErrorSkeleton key={error}>{error}</FormErrorSkeleton>,
        )}
      </div>
    </>
  );
};

export default JudgePromptField;
