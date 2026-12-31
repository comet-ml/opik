import capitalize from "lodash/capitalize";
import partition from "lodash/partition";
import round from "lodash/round";

import { NO_VALUE_OPERATORS, OPERATORS_MAP } from "@/constants/filters";
import { formatDate } from "@/lib/date";
import { getAllTemplateStringsFromContent } from "@/lib/llm";
import {
  EVAL_TRIGGER_SCOPE,
  EVALUATORS_RULE_SCOPE,
  EvaluatorsRule,
  LLMJudgeObject,
} from "@/types/automations";
import { Filter, FilterOperator } from "@/types/filters";
import { LLM_MESSAGE_ROLE, LLMMessage } from "@/types/llm";
import { COLUMN_TYPE, ColumnData } from "@/types/shared";
import {
  FILTER_COLUMNS_BY_SCOPE,
  SCOPE_ENTITY_LABEL,
  TRIGGER_SCOPE_LABEL,
} from "@/v2/pages-shared/automations/RuleEditorPanel/constants";
import {
  getUIRuleScope,
  normalizeFilters,
} from "@/v2/pages-shared/automations/RuleEditorPanel/helpers";
import { inlineVariableMappings } from "@/v2/pages-shared/automations/RuleEditorPanel/inlineVariableMappings";
import { convertLLMJudgeObjectToLLMJudgeData } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";

const joinMessages = (messages: LLMMessage[]) =>
  messages
    .map(({ content }) => getAllTemplateStringsFromContent(content).join("\n"))
    .filter((text) => text.trim())
    .join("\n\n");

// The same split as the rule editor, where a decision model has no instructions.
export const getPromptParts = (
  code: LLMJudgeObject,
  isDecisionModel: boolean,
) => {
  const { messages, variables } = convertLLMJudgeObjectToLLMJudgeData(code);
  const [instructions, dataToJudge] = partition(
    inlineVariableMappings(messages, variables),
    ({ role }) => !isDecisionModel && role === LLM_MESSAGE_ROLE.system,
  );

  return {
    instructions: joinMessages(instructions),
    dataToJudge: joinMessages(dataToJudge),
  };
};

const formatFilter = (filter: Filter, columns: ColumnData<unknown>[]) => {
  const column = columns.find(({ id }) => id === filter.field);
  const operators = OPERATORS_MAP[filter.type as COLUMN_TYPE] ?? [];
  const operator =
    operators.find(({ value }) => value === filter.operator)?.label ??
    filter.operator.replace(/_/g, " ");
  const value =
    filter.type === COLUMN_TYPE.time
      ? formatDate(String(filter.value))
      : filter.value;

  return [
    column?.label ?? filter.field,
    filter.key,
    operator,
    NO_VALUE_OPERATORS.includes(filter.operator as FilterOperator) ? "" : value,
  ]
    .filter((part) => part !== undefined && part !== "")
    .join(" ");
};

export const getFilterLabels = (rule: EvaluatorsRule) => {
  const columns = FILTER_COLUMNS_BY_SCOPE[
    getUIRuleScope(rule.type)
  ] as ColumnData<unknown>[];

  return normalizeFilters(rule.filters ?? [], columns).map((filter) =>
    formatFilter(filter, columns),
  );
};

const getTriggerScope = (rule: EvaluatorsRule) =>
  rule.trigger_scope ?? EVAL_TRIGGER_SCOPE.production;

export const getScopeLabel = (rule: EvaluatorsRule) => {
  const scope = getUIRuleScope(rule.type);

  return capitalize(
    scope === EVALUATORS_RULE_SCOPE.trace
      ? TRIGGER_SCOPE_LABEL[getTriggerScope(rule)]
      : SCOPE_ENTITY_LABEL[scope],
  );
};

// Experiment traces are always scored in full, so sampling and filters say nothing about a rule that runs only on them.
export const hasSamplingAndFilters = (rule: EvaluatorsRule) =>
  getTriggerScope(rule) !== EVAL_TRIGGER_SCOPE.experiment;

export const getSamplingText = (rule: EvaluatorsRule) =>
  [
    `${round(rule.sampling_rate * 100, 1)}% of`,
    rule.filters?.length ? "matching" : "",
    getTriggerScope(rule) === EVAL_TRIGGER_SCOPE.both ? "production" : "",
    SCOPE_ENTITY_LABEL[getUIRuleScope(rule.type)],
  ]
    .filter(Boolean)
    .join(" ");
