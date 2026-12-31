import React, { useCallback, useState } from "react";
import {
  Braces,
  CircleHelp,
  Clock,
  Code,
  Hash,
  LucideIcon,
  Pencil,
  Settings2,
  Text,
  User,
} from "lucide-react";

import { getTimeFromNow } from "@/lib/date";
import { formatExactCost } from "@/lib/money";
import { cn } from "@/lib/utils";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import ColoredTag from "@/shared/ColoredTag/ColoredTag";
import CopyButton from "@/shared/CopyButton/CopyButton";
import {
  EVALUATORS_RULE_SCOPE,
  EvaluatorsRule,
  LLMJudgeObject,
  PythonCodeObject,
  UI_EVALUATORS_RULE_TYPE,
} from "@/types/automations";
import { LLM_SCHEMA_TYPE } from "@/types/llm";
import { Button } from "@/ui/button";
import { Card } from "@/ui/card";
import { Tag } from "@/ui/tag";
import { SCORE_TYPE } from "@/v2/pages-shared/automations/RuleEditorPanel/constants";
import {
  getRuleUIType,
  getUIRuleScope,
} from "@/v2/pages-shared/automations/RuleEditorPanel/helpers";
import PromptSectionHeader from "@/v2/pages-shared/automations/RuleEditorPanel/PromptSectionHeader";
import RuleEditorPanel from "@/v2/pages-shared/automations/RuleEditorPanel/RuleEditorPanel";
import {
  getFilterLabels,
  getPromptParts,
  getSamplingText,
  getScopeLabel,
  hasSamplingAndFilters,
} from "@/v2/pages/OnlineEvaluationRulePage/RuleConfigTab/helpers";
import {
  RuleConfigCard,
  RuleConfigRow,
  RuleConfigRows,
} from "@/v2/pages/OnlineEvaluationRulePage/RuleConfigTab/RuleConfigCard";

const TAG_CLASS =
  "flex items-center rounded-md border-accent bg-primary-foreground font-medium text-foreground";

const PromptPart: React.FC<{
  icon: LucideIcon;
  iconClassName: string;
  label: string;
  text: string;
}> = ({ icon, iconClassName, label, text }) => (
  <div className="comet-body-xs rounded-md border border-border bg-background px-2 pb-2">
    <PromptSectionHeader
      icon={icon}
      iconClassName={iconClassName}
      label={label}
      className="px-0 text-muted-slate"
    />
    <p className="whitespace-pre-wrap break-words">{text}</p>
  </div>
);

const ScoreTypeTag: React.FC<{ type: LLM_SCHEMA_TYPE }> = ({ type }) => {
  const { label, icon: Icon } = SCORE_TYPE[type];

  return (
    <Tag className={cn(TAG_CLASS, "gap-1")}>
      <Icon className="size-3 shrink-0 text-muted-slate" />
      {label}
    </Tag>
  );
};

const ScoreRows: React.FC<{ scores: LLMJudgeObject["schema"] }> = ({
  scores,
}) => (
  <RuleConfigRows>
    {scores.map((score) => (
      <div
        key={score.name}
        className="grid min-h-8 grid-cols-6 items-center gap-2 px-2 py-1"
      >
        <span className="break-words">{score.name}</span>
        <div className="flex">
          <ScoreTypeTag type={score.type} />
        </div>
        <span className="col-span-4 whitespace-pre-wrap break-words text-muted-slate">
          {score.description}
        </span>
      </div>
    ))}
  </RuleConfigRows>
);

const LLMJudgeCards: React.FC<{ code: LLMJudgeObject }> = ({ code }) => {
  const { instructions, dataToJudge } = getPromptParts(code, false);

  return (
    <>
      <RuleConfigCard
        icon={Text}
        iconClassName="bg-[var(--rule-icon-llm-judge)]"
        title="Prompt"
        action={
          <CopyButton
            text={[instructions, dataToJudge].filter(Boolean).join("\n\n")}
            message="Prompt copied"
            tooltipText="Copy prompt"
            size="icon-2xs"
            variant="minimal"
          />
        }
      >
        {instructions && (
          <PromptPart
            icon={Text}
            iconClassName="bg-[var(--rule-icon-llm-judge)]"
            label="Instructions"
            text={instructions}
          />
        )}
        {dataToJudge && (
          <PromptPart
            icon={Braces}
            iconClassName="bg-emerald-300"
            label="Data to judge"
            text={dataToJudge}
          />
        )}
      </RuleConfigCard>
      <RuleConfigCard icon={Hash} iconClassName="bg-teal-500" title="Scores">
        <ScoreRows scores={code.schema} />
      </RuleConfigCard>
    </>
  );
};

const DecisionModelCards: React.FC<{ code: LLMJudgeObject }> = ({ code }) => {
  const { dataToJudge } = getPromptParts(code, true);

  return (
    <>
      <RuleConfigCard
        icon={CircleHelp}
        iconClassName="bg-[var(--rule-icon-decision-model)]"
        title="Questions"
      >
        <ScoreRows scores={code.schema} />
      </RuleConfigCard>
      <RuleConfigCard
        icon={Braces}
        iconClassName="bg-emerald-300"
        title="Data to judge"
        action={
          <CopyButton
            text={dataToJudge}
            message="Data to judge copied"
            tooltipText="Copy data to judge"
            size="icon-2xs"
            variant="minimal"
          />
        }
      >
        <p className="comet-body-xs whitespace-pre-wrap break-words rounded-md border border-border bg-background p-2">
          {dataToJudge}
        </p>
      </RuleConfigCard>
    </>
  );
};

type RuleConfigTabProps = {
  rule: EvaluatorsRule;
  projectId: string;
  canEdit: boolean;
};

const RuleConfigTab: React.FC<RuleConfigTabProps> = ({
  rule,
  projectId,
  canEdit,
}) => {
  const [isEditing, setIsEditing] = useState(false);
  const [editorKey, setEditorKey] = useState(0);

  // A new key for each opening, so the form starts from the saved rule and not from the last edit.
  const openEditor = useCallback(() => {
    setEditorKey((key) => key + 1);
    setIsEditing(true);
  }, []);

  const uiType = getRuleUIType(rule);
  const scope = getUIRuleScope(rule.type);
  const filterLabels = getFilterLabels(rule);
  const hasCostLimit =
    uiType === UI_EVALUATORS_RULE_TYPE.llm_judge &&
    scope !== EVALUATORS_RULE_SCOPE.span;

  return (
    <>
      <Card className="flex flex-col gap-3 p-3 shadow-none">
        <div className="comet-body-xs flex items-center gap-3 pl-1">
          <span className="flex items-center gap-1 text-muted-slate">
            <Clock className="size-3 shrink-0" />
            <span>{getTimeFromNow(rule.last_updated_at)}</span>
          </span>
          <span className="flex min-w-0 items-center gap-1 text-muted-slate">
            <User className="size-3 shrink-0" />
            <span className="break-all">{rule.last_updated_by}</span>
          </span>
          {canEdit && (
            <Button
              variant="ghost"
              size="2xs"
              className="ml-auto"
              onClick={openEditor}
            >
              <Pencil className="mr-1 size-3" />
              Edit
            </Button>
          )}
        </div>
        {uiType === UI_EVALUATORS_RULE_TYPE.python_code && (
          <RuleConfigCard
            icon={Code}
            iconClassName="bg-[var(--rule-icon-code)]"
            title="Python code"
          >
            <CodeHighlighter data={(rule.code as PythonCodeObject).metric} />
          </RuleConfigCard>
        )}
        {uiType === UI_EVALUATORS_RULE_TYPE.llm_judge && (
          <LLMJudgeCards code={rule.code as LLMJudgeObject} />
        )}
        {uiType === UI_EVALUATORS_RULE_TYPE.decision_model && (
          <DecisionModelCards code={rule.code as LLMJudgeObject} />
        )}
        <RuleConfigCard
          icon={Settings2}
          iconClassName="bg-pink-500"
          title="Run settings"
        >
          <RuleConfigRows>
            <RuleConfigRow label="Scope">
              <Tag className={TAG_CLASS}>{getScopeLabel(rule)}</Tag>
            </RuleConfigRow>
            {hasSamplingAndFilters(rule) && (
              <>
                <RuleConfigRow label="Sampling">
                  <span>{getSamplingText(rule)}</span>
                </RuleConfigRow>
                <RuleConfigRow label="Filters">
                  {filterLabels.length ? (
                    filterLabels.map((label, index) => (
                      <ColoredTag
                        key={index}
                        label={label}
                        size="default"
                        variant="default"
                        className={TAG_CLASS}
                      />
                    ))
                  ) : (
                    <span>None</span>
                  )}
                </RuleConfigRow>
              </>
            )}
            {hasCostLimit && (
              <RuleConfigRow label="Cost limit">
                <span>
                  {formatExactCost(
                    (rule.code as LLMJudgeObject).max_cost_usd,
                    "No limit",
                  )}
                </span>
              </RuleConfigRow>
            )}
          </RuleConfigRows>
        </RuleConfigCard>
      </Card>
      {canEdit && (
        <RuleEditorPanel
          key={editorKey}
          open={isEditing}
          setOpen={setIsEditing}
          projectId={projectId}
          rule={rule}
        />
      )}
    </>
  );
};

export default RuleConfigTab;
