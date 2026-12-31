import { ChartBarBig, Hash, LucideIcon, ToggleRight } from "lucide-react";
import { TRACE_DATA_TYPE } from "@/hooks/useTracesOrSpansList";
import {
  COLUMN_CUSTOM_ID,
  COLUMN_FEEDBACK_SCORES_ID,
  COLUMN_METADATA_ID,
  COLUMN_TYPE,
  ColumnData,
} from "@/types/shared";
import {
  EVAL_TRIGGER_SCOPE,
  EVALUATORS_RULE_SCOPE,
  PythonCodeObject,
  UI_EVALUATORS_RULE_TYPE,
} from "@/types/automations";
import {
  LLM_JUDGE,
  LLM_MESSAGE_ROLE,
  LLM_SCHEMA_TYPE,
  LLMMessage,
  MessageContent,
} from "@/types/llm";
import { DECISION_MODELS } from "@/constants/decisionModels";
import { PROVIDER_MODEL_TYPE, PROVIDER_TYPE } from "@/types/providers";
import {
  DEFAULT_PYTHON_CODE_SPAN_DATA,
  DEFAULT_PYTHON_CODE_THREAD_DATA,
  DEFAULT_PYTHON_CODE_TRACE_DATA,
} from "@/constants/llm";

export const DEFAULT_SAMPLING_RATE = 1;

export const RULE_LAST_PICKED_MODEL = "online-evaluation-last-picked-model";

export const RULE_DEFAULT_MODEL_BY_PROVIDER: Partial<
  Record<PROVIDER_TYPE, PROVIDER_MODEL_TYPE>
> = {
  [PROVIDER_TYPE.OPIK_FREE]: PROVIDER_MODEL_TYPE.OPIK_FREE_MODEL,
  [PROVIDER_TYPE.OPEN_AI]: PROVIDER_MODEL_TYPE.GPT_5_5,
  [PROVIDER_TYPE.ANTHROPIC]: PROVIDER_MODEL_TYPE.CLAUDE_HAIKU_4_5,
  [PROVIDER_TYPE.GEMINI]: PROVIDER_MODEL_TYPE.GEMINI_3_5_FLASH_LITE,
  [PROVIDER_TYPE.VERTEX_AI]:
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_5_FLASH_LITE,
  [PROVIDER_TYPE.OPEN_ROUTER]: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
};

const DEFAULT_LLM_CONFIG = {
  temperature: 0.0,
  seed: null,
  custom_parameters: null,
};

const EMPTY_JUDGE_DATA = {
  model: "",
  config: DEFAULT_LLM_CONFIG,
  template: LLM_JUDGE.custom,
  messages: [] as LLMMessage[],
  variables: {},
  schema: [
    {
      name: "",
      description: "",
      type: LLM_SCHEMA_TYPE.BOOLEAN,
      unsaved: false,
    },
  ],
  maxCostUsd: null,
};

export const createRulePrompt = (content = ""): LLMMessage[] => [
  { id: "rule-prompt", role: LLM_MESSAGE_ROLE.user, content },
];

// A judge's instructions go in the system prompt and only the data in the user prompt: gateways that screen
// user messages for prompt injection block instruction text sent as a user.
export const createJudgePrompt = (
  systemContent: string,
  userContent: MessageContent,
): LLMMessage[] => [
  {
    id: "rule-system-prompt",
    role: LLM_MESSAGE_ROLE.system,
    content: systemContent,
  },
  { id: "rule-prompt", role: LLM_MESSAGE_ROLE.user, content: userContent },
];

export const EXAMPLE_VARIABLE: Record<EVALUATORS_RULE_SCOPE, string> = {
  [EVALUATORS_RULE_SCOPE.trace]: "{{input}}",
  [EVALUATORS_RULE_SCOPE.span]: "{{input}}",
  [EVALUATORS_RULE_SCOPE.thread]: "{{context}}",
};

export const WHOLE_OBJECT_VARIABLE: Record<EVALUATORS_RULE_SCOPE, string> = {
  [EVALUATORS_RULE_SCOPE.trace]: "{{trace}}",
  [EVALUATORS_RULE_SCOPE.span]: "{{span}}",
  [EVALUATORS_RULE_SCOPE.thread]: "{{context}}",
};

const INPUT_OUTPUT_DATA = "INPUT:\n{{input}}\n\nOUTPUT:\n{{output}}";

export const DECISION_MODEL_DEFAULT_PROMPT = INPUT_OUTPUT_DATA;

const JUDGE_DEFAULT_USER_PROMPT: Record<EVALUATORS_RULE_SCOPE, string> = {
  [EVALUATORS_RULE_SCOPE.trace]: INPUT_OUTPUT_DATA,
  [EVALUATORS_RULE_SCOPE.span]: INPUT_OUTPUT_DATA,
  [EVALUATORS_RULE_SCOPE.thread]: "CONVERSATION:\n{{context}}",
};

export const createInitialRulePrompt = (
  uiType: UI_EVALUATORS_RULE_TYPE,
  scope: EVALUATORS_RULE_SCOPE,
) =>
  uiType === UI_EVALUATORS_RULE_TYPE.decision_model
    ? createRulePrompt(DECISION_MODEL_DEFAULT_PROMPT)
    : createJudgePrompt("", JUDGE_DEFAULT_USER_PROMPT[scope]);

const getTaskCompletionData = (
  instructions: string,
  data: string,
  variables: Record<string, string>,
) => ({
  ...EMPTY_JUDGE_DATA,
  messages: createJudgePrompt(instructions, data),
  variables,
});

export const TASK_COMPLETION_DATA = {
  [EVALUATORS_RULE_SCOPE.trace]: getTaskCompletionData(
    [
      "You are an impartial judge. Decide if the agent completed the task the user asked for.",
      "",
      "## How to judge",
      "- Find the user's request in the trace input.",
      "- Check the steps the agent took and the final output, not only the final answer.",
      "",
      "## Score",
      "- true: the final output achieves the user's goal.",
      "- false: the task is incomplete, wrong or not attempted, or the agent claims success without doing the work.",
      "",
      "Explain the score in one sentence.",
    ].join("\n"),
    "## Trace\n{{trace}}",
    { trace: "trace" },
  ),
  [EVALUATORS_RULE_SCOPE.thread]: getTaskCompletionData(
    [
      "You are an impartial judge. Decide if the agent completed what the user asked for in this conversation.",
      "",
      "## How to judge",
      "- Find what the user wanted, including follow-up requests.",
      "- Check the agent's replies against each request.",
      "",
      "## Score",
      "- true: the agent achieved the user's goal by the end of the conversation.",
      "- false: a request is incomplete, answered wrongly or ignored.",
      "",
      "Explain the score in one sentence that points to a specific message.",
    ].join("\n"),
    "## Conversation\n{{context}}",
    { context: "" },
  ),
  [EVALUATORS_RULE_SCOPE.span]: getTaskCompletionData(
    [
      "You are an impartial judge. Decide if this step completed the task it was given.",
      "",
      "## How to judge",
      "- Find the task in the span input.",
      "- Check if the span output does that task.",
      "",
      "## Score",
      "- true: the output completes the task correctly.",
      "- false: the output is incomplete, wrong, an error, or does not match the input.",
      "",
      "Explain the score in one sentence.",
    ].join("\n"),
    "## Span\n{{span}}",
    { span: "span" },
  ),
};

const DEFAULT_LLM_AS_JUDGE_DATA = {
  [EVALUATORS_RULE_SCOPE.trace]: EMPTY_JUDGE_DATA,
  [EVALUATORS_RULE_SCOPE.thread]: EMPTY_JUDGE_DATA,
  [EVALUATORS_RULE_SCOPE.span]: EMPTY_JUDGE_DATA,
};

const DECISION_MODEL_DEFAULT_DATA = {
  ...EMPTY_JUDGE_DATA,
  model: DECISION_MODELS[0].value,
  api: "decisions" as const,
};

const DEFAULT_DECISION_MODEL_DATA = {
  [EVALUATORS_RULE_SCOPE.trace]: DECISION_MODEL_DEFAULT_DATA,
  [EVALUATORS_RULE_SCOPE.thread]: DECISION_MODEL_DEFAULT_DATA,
  [EVALUATORS_RULE_SCOPE.span]: DECISION_MODEL_DEFAULT_DATA,
};

export const getDefaultJudgeData = (uiType: UI_EVALUATORS_RULE_TYPE) =>
  uiType === UI_EVALUATORS_RULE_TYPE.decision_model
    ? DEFAULT_DECISION_MODEL_DATA
    : DEFAULT_LLM_AS_JUDGE_DATA;

export const DERIVED_FIELDS = [
  "llmJudgeDetails.variables",
  "llmJudgeDetails.parsingVariablesError",
  "pythonCodeDetails.arguments",
  "pythonCodeDetails.parsingArgumentsError",
];

export const isDerivedField = (name: string) =>
  DERIVED_FIELDS.some(
    (field) => name === field || name.startsWith(`${field}.`),
  );

export const DEFAULT_PYTHON_CODE_DATA: Record<
  EVALUATORS_RULE_SCOPE,
  PythonCodeObject
> = {
  [EVALUATORS_RULE_SCOPE.trace]: DEFAULT_PYTHON_CODE_TRACE_DATA,
  [EVALUATORS_RULE_SCOPE.thread]: DEFAULT_PYTHON_CODE_THREAD_DATA,
  [EVALUATORS_RULE_SCOPE.span]: DEFAULT_PYTHON_CODE_SPAN_DATA,
};

export const TRACE_FILTER_COLUMNS: ColumnData<TRACE_DATA_TYPE>[] = [
  { id: "id", label: "ID", type: COLUMN_TYPE.string },
  { id: "name", label: "Name", type: COLUMN_TYPE.string },
  { id: "input", label: "Input", type: COLUMN_TYPE.dictionary },
  { id: "output", label: "Output", type: COLUMN_TYPE.dictionary },
  { id: "duration", label: "Duration (s)", type: COLUMN_TYPE.duration },
  { id: COLUMN_METADATA_ID, label: "Metadata", type: COLUMN_TYPE.dictionary },
  { id: "tags", label: "Tags", type: COLUMN_TYPE.list, iconType: "tags" },
  { id: "thread_id", label: "Thread ID", type: COLUMN_TYPE.string },
  {
    id: COLUMN_FEEDBACK_SCORES_ID,
    label: "Feedback scores",
    type: COLUMN_TYPE.numberDictionary,
  },
];

export const THREAD_FILTER_COLUMNS: ColumnData<TRACE_DATA_TYPE>[] = [
  { id: "status", label: "Status", type: COLUMN_TYPE.string },
  { id: "created_at", label: "Created at", type: COLUMN_TYPE.time },
  { id: "last_updated_at", label: "Last updated at", type: COLUMN_TYPE.time },
  { id: "duration", label: "Duration (s)", type: COLUMN_TYPE.duration },
  { id: "tags", label: "Tags", type: COLUMN_TYPE.list, iconType: "tags" },
  {
    id: COLUMN_FEEDBACK_SCORES_ID,
    label: "Feedback scores",
    type: COLUMN_TYPE.numberDictionary,
  },
];

export const SPAN_FILTER_COLUMNS: ColumnData<TRACE_DATA_TYPE>[] = [
  { id: "id", label: "ID", type: COLUMN_TYPE.string },
  { id: "name", label: "Name", type: COLUMN_TYPE.string },
  { id: "input", label: "Input", type: COLUMN_TYPE.string },
  { id: "output", label: "Output", type: COLUMN_TYPE.string },
  { id: "duration", label: "Duration (s)", type: COLUMN_TYPE.duration },
  { id: COLUMN_METADATA_ID, label: "Metadata", type: COLUMN_TYPE.dictionary },
  { id: "tags", label: "Tags", type: COLUMN_TYPE.list, iconType: "tags" },
  { id: "type", label: "Type", type: COLUMN_TYPE.category },
  { id: "model", label: "Model", type: COLUMN_TYPE.string },
  { id: "provider", label: "Provider", type: COLUMN_TYPE.string },
  { id: "usage.total_tokens", label: "Total tokens", type: COLUMN_TYPE.number },
  {
    id: "usage.prompt_tokens",
    label: "Total input tokens",
    type: COLUMN_TYPE.number,
  },
  {
    id: "usage.completion_tokens",
    label: "Total output tokens",
    type: COLUMN_TYPE.number,
  },
  {
    id: "total_estimated_cost",
    label: "Estimated cost",
    type: COLUMN_TYPE.cost,
  },
  { id: "error_info", label: "Errors", type: COLUMN_TYPE.errors },
  {
    id: COLUMN_FEEDBACK_SCORES_ID,
    label: "Feedback scores",
    type: COLUMN_TYPE.numberDictionary,
  },
  {
    id: COLUMN_CUSTOM_ID,
    label: "Custom filter",
    type: COLUMN_TYPE.dictionary,
  },
];

export const FILTER_COLUMNS_BY_SCOPE: Record<
  EVALUATORS_RULE_SCOPE,
  ColumnData<TRACE_DATA_TYPE>[]
> = {
  [EVALUATORS_RULE_SCOPE.trace]: TRACE_FILTER_COLUMNS,
  [EVALUATORS_RULE_SCOPE.thread]: THREAD_FILTER_COLUMNS,
  [EVALUATORS_RULE_SCOPE.span]: SPAN_FILTER_COLUMNS,
};

export const SCORE_TYPE: Record<
  LLM_SCHEMA_TYPE,
  { label: string; icon: LucideIcon }
> = {
  [LLM_SCHEMA_TYPE.INTEGER]: { label: "Integer", icon: Hash },
  [LLM_SCHEMA_TYPE.DOUBLE]: { label: "Number", icon: ChartBarBig },
  [LLM_SCHEMA_TYPE.BOOLEAN]: { label: "Boolean", icon: ToggleRight },
};

export const SCOPE_ENTITY_LABEL: Record<EVALUATORS_RULE_SCOPE, string> = {
  [EVALUATORS_RULE_SCOPE.trace]: "traces",
  [EVALUATORS_RULE_SCOPE.thread]: "threads",
  [EVALUATORS_RULE_SCOPE.span]: "spans",
};

export const TRIGGER_SCOPE_LABEL: Record<EVAL_TRIGGER_SCOPE, string> = {
  [EVAL_TRIGGER_SCOPE.production]: "production traces",
  [EVAL_TRIGGER_SCOPE.experiment]: "experiment traces",
  [EVAL_TRIGGER_SCOPE.both]: "all traces",
};
