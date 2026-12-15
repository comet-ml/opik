import { z } from "zod";
import has from "lodash/has";
import isString from "lodash/isString";
import uniq from "lodash/uniq";
import omit from "lodash/omit";
import isEmpty from "lodash/isEmpty";
import isPlainObject from "lodash/isPlainObject";
import {
  LLMJudgeObject,
  LLMJudgeModelApi,
  EVALUATORS_RULE_SCOPE,
  UI_EVALUATORS_RULE_TYPE,
  EVALUATORS_RULE_TYPE,
  EVAL_TRIGGER_SCOPE,
} from "@/types/automations";
import {
  ANTHROPIC_THINKING_EFFORT_VALUES,
  AnthropicThinkingEffort,
  COMPOSED_PROVIDER_TYPE,
  GeminiThinkingLevel,
  OPENAI_REASONING_EFFORT_VALUES,
  OpenAIReasoningEffort,
  OpenAiPipelineMode,
  PROVIDER_MODEL_TYPE,
  PROVIDER_TYPE,
} from "@/types/providers";
import {
  getAnthropicThinkingEffortOptions,
  getNestedThinkingEffort,
  getOpenAIReasoningEffortOptions,
  getOpenRouterReasoningEffortOptions,
  getThinkingLevelOptions,
  knowsAnthropicEffortLevels,
  leavesThinkingToModel,
  resolveSamplingParams,
  updateProviderConfig,
  withoutThinkingAmount,
  withThinkingEffort,
} from "@/lib/modelUtils";
import {
  getProviderFromModel,
  parseComposedProviderType,
} from "@/lib/provider";
import {
  LLM_JUDGE,
  LLM_MESSAGE_ROLE,
  LLM_SCHEMA_TYPE,
  LLMJudgeSchema,
  LLMMessage,
  ProviderMessageType,
} from "@/types/llm";
import {
  EXAMPLE_VARIABLE,
  WHOLE_OBJECT_VARIABLE,
} from "@/v2/pages-shared/automations/RuleEditorPanel/constants";
import { generateRandomString } from "@/lib/utils";
import { COLUMN_TYPE } from "@/types/shared";
import {
  isDecisionModel,
  supportsImageInput,
  supportsVideoInput,
} from "@/lib/modelCapabilities";
import {
  RESERVED_SPAN_LLM_JUDGE_VARIABLES,
  RESERVED_TRACE_LLM_JUDGE_VARIABLES,
} from "@/constants/llm";
import {
  hasImagesInContent,
  getTextFromMessageContent,
  hasVideosInContent,
} from "@/lib/llm";

const RuleNameSchema = z
  .string({
    error: "Rule name is required",
  })
  .min(1, { message: "Rule name is required" });

const ProjectIdsSchema = z
  .array(z.string())
  .min(1, { message: "At least one project is required" });

const SamplingRateSchema = z.number();

const ScopeSchema = z.nativeEnum(EVALUATORS_RULE_SCOPE);

export const FilterSchema = z.object({
  id: z.string(),
  field: z.string(),
  type: z.nativeEnum(COLUMN_TYPE).or(z.literal("")),
  operator: z.union([
    z.literal("contains"),
    z.literal("not_contains"),
    z.literal("starts_with"),
    z.literal("ends_with"),
    z.literal("is_empty"),
    z.literal("is_not_empty"),
    z.literal("in"),
    z.literal("not_in"),
    z.literal("="),
    z.literal("!="),
    z.literal(">"),
    z.literal(">="),
    z.literal("<"),
    z.literal("<="),
    z.literal(""),
  ]),
  key: z.string().optional(),
  value: z.union([z.string(), z.number()]),
  error: z.string().optional(),
});

export const FiltersSchema = z
  .array(FilterSchema)
  .superRefine((filters, ctx) => {
    filters.forEach((filter, index) => {
      if (!filter.field || filter.field.trim().length === 0) return;

      if (!filter.operator || filter.operator.trim().length === 0) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: "Operator is required",
          path: [index, "operator"],
        });
      }

      if (
        filter.operator &&
        filter.operator !== "is_empty" &&
        filter.operator !== "is_not_empty"
      ) {
        const valueString = String(filter.value || "").trim();
        if (valueString.length === 0) {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message: "Value is required for this operator",
            path: [index, "value"],
          });
        }
      }

      const isKeyOptionalField =
        filter.field === "input" || filter.field === "output";
      if (
        (filter.type === COLUMN_TYPE.dictionary ||
          filter.type === COLUMN_TYPE.numberDictionary) &&
        !isKeyOptionalField &&
        (!filter.key || filter.key.trim().length === 0)
      ) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: "Key is required for dictionary fields",
          path: [index, "key"],
        });
      }

      if (filter.error) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: filter.error,
          path: [index, "value"],
        });
      }
    });
  });

type LLMJudgeRefineData = {
  model: string;
  api?: LLMJudgeModelApi;
  messages: LLMMessage[];
  variables: Record<string, string>;
  parsingVariablesError?: boolean;
  schema: LLMJudgeSchema[];
};

export const MAX_DECISION_MODEL_CATEGORIES = 50;

const refineCategoricalScores = (
  data: LLMJudgeRefineData,
  ctx: z.RefinementCtx,
) => {
  data.schema.forEach((score, index) => {
    if (score.type !== LLM_SCHEMA_TYPE.CATEGORICAL) return;
    const categories = score.categories ?? [];
    if (
      categories.length < 2 ||
      categories.length > MAX_DECISION_MODEL_CATEGORIES
    ) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: `Add 2 to ${MAX_DECISION_MODEL_CATEGORIES} categories`,
        path: ["schema", index, "categories"],
      });
    }
    const names = categories.map((category) => category.name.trim());
    names.forEach((name, categoryIndex) => {
      if (!name || names.indexOf(name) !== categoryIndex) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message: name ? "Category names must be unique" : "Name the category",
          path: ["schema", index, "categories", categoryIndex, "name"],
        });
      }
    });
  });
};

const DECISION_MODEL_FORBIDDEN_VARIABLE_BY_SCOPE: Partial<
  Record<EVALUATORS_RULE_SCOPE, string>
> = {
  [EVALUATORS_RULE_SCOPE.trace]: RESERVED_TRACE_LLM_JUDGE_VARIABLES.trace,
  [EVALUATORS_RULE_SCOPE.span]: RESERVED_SPAN_LLM_JUDGE_VARIABLES.span,
};

const hasSingleUserMessage = (messages: LLMMessage[]) =>
  messages.length === 1 && messages[0].role === LLM_MESSAGE_ROLE.user;

const isTextOnlyMessage = (message: LLMMessage) =>
  isString(message.content) ||
  message.content.every((part) => part.type === "text");

// The user prompt is the last message: a judge's system prompt comes before it.
const getUserPromptPath = (messages: LLMMessage[]) => [
  "messages",
  Math.max(messages.length - 1, 0),
  "content",
];

const requirePrompt = (
  data: { messages: LLMMessage[]; parsingVariablesError?: boolean },
  ctx: z.RefinementCtx,
) => {
  const message = !data.messages.length
    ? "Select a template or write your own prompt"
    : data.parsingVariablesError
      ? "A variable is not written correctly, use {{name}}"
      : null;
  if (!message) return;
  ctx.addIssue({
    code: z.ZodIssueCode.custom,
    message,
    path: getUserPromptPath(data.messages),
  });
};

const requireDataToJudge = (
  data: LLMJudgeRefineData,
  ctx: z.RefinementCtx,
  scope: EVALUATORS_RULE_SCOPE,
) => {
  const message = isDecisionModel(data.model, data.api)
    ? `Data to judge is required, for example ${EXAMPLE_VARIABLE[scope]}.`
    : `Data to judge is required. Try ${WHOLE_OBJECT_VARIABLE[scope]} to send the whole ${scope}.`;
  data.messages.forEach((judgeMessage, index) => {
    // A judge's system prompt is optional: an empty one is left out on save.
    if (
      judgeMessage.role === LLM_MESSAGE_ROLE.system ||
      judgeMessage.content.length
    )
      return;
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message,
      path: ["messages", index, "content"],
    });
  });
};

const requirePromptVariable = (
  data: LLMJudgeRefineData,
  ctx: z.RefinementCtx,
) => {
  if (data.parsingVariablesError || Object.keys(data.variables).length) return;
  ctx.addIssue({
    code: z.ZodIssueCode.custom,
    message: "Add at least one variable, for example {{input}}",
    path: getUserPromptPath(data.messages),
  });
};

const requireNoCategoricalScore = (
  data: LLMJudgeRefineData,
  ctx: z.RefinementCtx,
) => {
  if (data.schema.some((score) => score.type === LLM_SCHEMA_TYPE.CATEGORICAL)) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Category scores need a decision model",
      path: ["schema"],
    });
  }
};

const refineDecisionModelRule = (
  data: LLMJudgeRefineData,
  ctx: z.RefinementCtx,
  scope: EVALUATORS_RULE_SCOPE,
) => {
  if (!isDecisionModel(data.model, data.api)) {
    requireNoCategoricalScore(data, ctx);
    return;
  }
  if (!data.messages.length) {
    return;
  }

  if (!data.schema.length) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Decision models need at least one score",
      path: ["schema"],
    });
  }

  data.schema.forEach((score, index) => {
    if (!score.description?.trim()) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: "Write the question for this score",
        path: ["schema", index, "description"],
      });
    }
  });

  if (
    data.schema.some(
      (score) =>
        score.type !== LLM_SCHEMA_TYPE.BOOLEAN &&
        score.type !== LLM_SCHEMA_TYPE.CATEGORICAL,
    )
  ) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Decision models only support Yes / No and category questions",
      path: ["schema"],
    });
  }

  refineCategoricalScores(data, ctx);

  if (!hasSingleUserMessage(data.messages)) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Decision models need exactly one user message",
      path: ["messages", Math.max(data.messages.length - 1, 0), "content"],
    });
  }

  data.messages.forEach((message, index) => {
    if (!isTextOnlyMessage(message)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: "Decision models only accept text messages",
        path: ["messages", index, "content"],
      });
    }
  });

  const forbiddenVariable = DECISION_MODEL_FORBIDDEN_VARIABLE_BY_SCOPE[scope];
  Object.entries(data.variables).forEach(([key, value]) => {
    if (forbiddenVariable && value === forbiddenVariable) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message: `Decision models don't support the "${forbiddenVariable}" variable, map it to a trace or span field instead`,
        path: ["variables", key],
      });
    }
  });
};

const LLMJudgeBaseSchema = z.object({
  model: z
    .string({
      error: "Model is required",
    })
    .min(1, { message: "Model is required" }),
  // Set by Decision model rules: gpt-6-luna is a chat model too, so its rules say which API to call.
  api: z.literal("decisions").optional(),
  config: z.object({
    temperature: z.number().optional(),
    seed: z
      .number()
      .int({ message: "Seed must be a non-negative integer" })
      .min(0, { message: "Seed must be a non-negative integer" })
      .optional()
      .nullable(),
    custom_parameters: z.record(z.string(), z.unknown()).optional().nullable(),
    thinkingLevel: z
      .enum(["auto", "off", "minimal", "low", "medium", "high"])
      .optional(),
    // Same arrangement for the Anthropic effort, which the judge reads from
    // custom_parameters.output_config.effort.
    thinkingEffort: z
      .enum(["off", ...ANTHROPIC_THINKING_EFFORT_VALUES])
      .optional(),
    // OpenAI's sits under custom_parameters.reasoning_effort (or reasoning.effort, next to other
    // reasoning keys), OpenRouter's under custom_parameters.reasoning.effort.
    reasoningEffort: z.enum(OPENAI_REASONING_EFFORT_VALUES).optional(),
  }),
  template: z.nativeEnum(LLM_JUDGE),
  messages: z.array(
    z.object({
      id: z.string(),
      content: z.union([
        z.string(),
        z.array(
          z.union([
            z.object({ type: z.literal("text"), text: z.string() }),
            z.object({
              type: z.literal("image_url"),
              image_url: z.object({ url: z.string() }),
            }),
            z.object({
              type: z.literal("video_url"),
              video_url: z.object({ url: z.string() }),
            }),
            z.object({
              type: z.literal("audio_url"),
              audio_url: z.object({ url: z.string() }),
            }),
          ]),
        ),
      ]),
      role: z.nativeEnum(LLM_MESSAGE_ROLE),
    }),
  ),
  parsingVariablesError: z.boolean().optional(),
  schema: z
    .array(
      z.object({
        name: z.string().min(1, { message: "Score name is required" }),
        type: z.nativeEnum(LLM_SCHEMA_TYPE),
        description: z.string(),
        categories: z
          .array(
            z.object({
              name: z.string(),
              description: z.string().optional(),
            }),
          )
          .optional(),
        unsaved: z
          .boolean()
          .optional()
          .refine((value): boolean => !value, {
            message: "Changes not saved",
          }),
      }),
    )
    .refine(
      (schema) => {
        const schemaNames = schema.map((s) => s.name);

        return schemaNames.length === uniq(schemaNames).length;
      },
      { message: "All score definition names should be unique" },
    ),
  maxCostUsd: z
    .number()
    .positive({ message: "Budget must be a positive amount" })
    .optional()
    .nullable(),
});

export const LLMJudgeDetailsTraceFormSchema = LLMJudgeBaseSchema.extend({
  variables: z.record(
    z.string(),
    z
      .string()
      .min(1, { message: "Key is required" })
      .regex(/^(input|output|metadata)(\.|$)|^spans$|^trace$/, {
        message: `Key is invalid, it should be "input", "output", "metadata" (e.g. "input.message" or just "input" for the whole object), the reserved word "spans" to inject the trace's spans list, or "trace" to inject the trace skeleton with attachments`,
      }),
  ),
}).superRefine((data, ctx) => {
  requireDataToJudge(data, ctx, EVALUATORS_RULE_SCOPE.trace);
  requirePrompt(data, ctx);
  refineDecisionModelRule(data, ctx, EVALUATORS_RULE_SCOPE.trace);
  requirePromptVariable(data, ctx);

  const hasImages = data.messages.some((message) =>
    hasImagesInContent(message.content),
  );
  const hasVideos = data.messages.some((message) =>
    hasVideosInContent(message.content),
  );

  if (hasImages || hasVideos) {
    const modelSupportsImages = supportsImageInput(data.model);
    const modelSupportsVideos = supportsVideoInput(data.model);
    const supportsMultimodal = modelSupportsImages || modelSupportsVideos;

    if (!supportsMultimodal) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message:
          "The selected model does not support media input. Please choose a model with vision capabilities or remove images from messages.",
        path: ["model"],
      });
    } else {
      if (hasImages && !modelSupportsImages) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message:
            "The selected model does not support image input. Please choose a model with vision capabilities or remove images from messages.",
          path: ["model"],
        });
      }
      if (hasVideos && !modelSupportsVideos) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message:
            "The selected model does not support video input. Please choose a model with video capabilities or remove videos from messages.",
          path: ["model"],
        });
      }
    }
  }
});

export const LLMJudgeDetailsSpanFormSchema = LLMJudgeBaseSchema.extend({
  variables: z.record(
    z.string(),
    z
      .string()
      .min(1, { message: "Key is required" })
      .regex(/^(input|output|metadata)(\.|$)|^span$/, {
        message: `Key is invalid, it should be "input", "output", "metadata" (e.g. "input.message" or just "input" for the whole object), or the reserved word "span" to inject the span with its attachments`,
      }),
  ),
}).superRefine((data, ctx) => {
  requireDataToJudge(data, ctx, EVALUATORS_RULE_SCOPE.span);
  requirePrompt(data, ctx);
  refineDecisionModelRule(data, ctx, EVALUATORS_RULE_SCOPE.span);
  requirePromptVariable(data, ctx);

  const hasImages = data.messages.some((message) =>
    hasImagesInContent(message.content),
  );
  const hasVideos = data.messages.some((message) =>
    hasVideosInContent(message.content),
  );

  if (hasImages || hasVideos) {
    const modelSupportsImages = supportsImageInput(data.model);
    const modelSupportsVideos = supportsVideoInput(data.model);
    const supportsMultimodal = modelSupportsImages || modelSupportsVideos;

    if (!supportsMultimodal) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        message:
          "The selected model does not support media input. Please choose a model with vision capabilities or remove images from messages.",
        path: ["model"],
      });
    } else {
      if (hasImages && !modelSupportsImages) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message:
            "The selected model does not support image input. Please choose a model with vision capabilities or remove images from messages.",
          path: ["model"],
        });
      }
      if (hasVideos && !modelSupportsVideos) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          message:
            "The selected model does not support video input. Please choose a model with video capabilities or remove videos from messages.",
          path: ["model"],
        });
      }
    }
  }
});

export const LLMJudgeDetailsThreadFormSchema = LLMJudgeBaseSchema.extend({
  variables: z.record(z.string(), z.string()),
}).superRefine((data, ctx) => {
  requireDataToJudge(data, ctx, EVALUATORS_RULE_SCOPE.thread);
  requirePrompt(data, ctx);
  if (isDecisionModel(data.model, data.api)) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message:
        "Thread rules don't support decision models, choose a trace or span scope",
      path: ["model"],
    });
  }
  requireNoCategoricalScore(data, ctx);

  const contextCount = data.messages.filter((m) => {
    const content = getTextFromMessageContent(m.content);
    return content.includes("{{context}}");
  }).length;

  if (contextCount < 1) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "At least one message should contain the {{context}} variable",
      path: ["messages", data.messages.length - 1, "content"],
    });
  }

  if (contextCount > 1) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Only one message can contain the {{context}} variable.",
      path: ["messages", data.messages.length - 1, "content"],
    });
  }

  data.messages.forEach((message, index) => {
    const content = getTextFromMessageContent(message.content);
    const matches = content.match(/{{([^}]+)}}/g);
    if (matches) {
      matches.forEach((match) => {
        if (match !== "{{context}}") {
          ctx.addIssue({
            code: z.ZodIssueCode.custom,
            message: `Template variable ${match} is not allowed. Only {{context}} is supported.`,
            path: ["messages", index, "content"],
          });
        }
      });
    }
  });
});

export const BasePythonCodeFormSchema = z.object({
  metric: z
    .string({
      error: "Code is required",
    })
    .min(1, { message: "Code is required" }),
});

export const PythonCodeDetailsTraceFormSchema = BasePythonCodeFormSchema.extend(
  {
    arguments: z.record(
      z.string(),
      z
        .string()
        .min(1, { message: "Key is required" })
        .regex(/^(input|output|metadata)(\.|$)|^spans$/, {
          message: `Key is invalid, it should be "input", "output", "metadata" (e.g. "input.message" or just "input" for the whole object), or the reserved word "spans" to inject the trace's spans list`,
        }),
    ),
    parsingArgumentsError: z.boolean().optional(),
  },
);

export const PythonCodeDetailsThreadFormSchema = BasePythonCodeFormSchema;

export const PythonCodeDetailsSpanFormSchema = BasePythonCodeFormSchema.extend({
  arguments: z.record(
    z.string(),
    z
      .string()
      .min(1, { message: "Key is required" })
      .regex(/^(input|output|metadata)(\.|$)/, {
        message: `Key is invalid, it should be "input", "output", "metadata", and follow this format: "input.[PATH]" For example: "input.message" or just "input" for the whole object`,
      }),
  ),
  parsingArgumentsError: z.boolean().optional(),
});

export const BaseEvaluationRuleFormSchema = z.object({
  ruleName: RuleNameSchema,
  projectIds: ProjectIdsSchema,
  samplingRate: SamplingRateSchema,
  scope: ScopeSchema,
  uiType: z.nativeEnum(UI_EVALUATORS_RULE_TYPE),
  enabled: z.boolean(),
  triggerScope: z.nativeEnum(EVAL_TRIGGER_SCOPE),
  filters: FiltersSchema,
});

export const LLMJudgeTraceEvaluationRuleFormSchema =
  BaseEvaluationRuleFormSchema.extend({
    type: z.literal(EVALUATORS_RULE_TYPE.llm_judge),
    llmJudgeDetails: LLMJudgeDetailsTraceFormSchema,
  });

export const LLMJudgeThreadEvaluationRuleFormSchema =
  BaseEvaluationRuleFormSchema.extend({
    type: z.literal(EVALUATORS_RULE_TYPE.thread_llm_judge),
    llmJudgeDetails: LLMJudgeDetailsThreadFormSchema,
  });

export const LLMJudgeSpanEvaluationRuleFormSchema =
  BaseEvaluationRuleFormSchema.extend({
    type: z.literal(EVALUATORS_RULE_TYPE.span_llm_judge),
    llmJudgeDetails: LLMJudgeDetailsSpanFormSchema,
  });

const requireScoreMethod = (
  details: { parsingArgumentsError?: boolean },
  ctx: z.RefinementCtx,
) => {
  if (details.parsingArgumentsError) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      path: ["metric"],
      message: "The code must define a score method.",
    });
  }
};

export const PythonCodeTraceEvaluationRuleFormSchema =
  BaseEvaluationRuleFormSchema.extend({
    type: z.literal(EVALUATORS_RULE_TYPE.python_code),
    pythonCodeDetails:
      PythonCodeDetailsTraceFormSchema.superRefine(requireScoreMethod),
  });

export const PythonCodeThreadEvaluationRuleFormSchema =
  BaseEvaluationRuleFormSchema.extend({
    type: z.literal(EVALUATORS_RULE_TYPE.thread_python_code),
    pythonCodeDetails: PythonCodeDetailsThreadFormSchema,
  });

export const PythonCodeSpanEvaluationRuleFormSchema =
  BaseEvaluationRuleFormSchema.extend({
    type: z.literal(EVALUATORS_RULE_TYPE.span_python_code),
    pythonCodeDetails:
      PythonCodeDetailsSpanFormSchema.superRefine(requireScoreMethod),
  });

export const EvaluationRuleFormSchema = z.discriminatedUnion("type", [
  LLMJudgeTraceEvaluationRuleFormSchema,
  LLMJudgeThreadEvaluationRuleFormSchema,
  LLMJudgeSpanEvaluationRuleFormSchema,
  PythonCodeTraceEvaluationRuleFormSchema,
  PythonCodeThreadEvaluationRuleFormSchema,
  PythonCodeSpanEvaluationRuleFormSchema,
]);

export type LLMJudgeDetailsTraceFormType = z.infer<
  typeof LLMJudgeDetailsTraceFormSchema
>;

export type LLMJudgeDetailsThreadFormType = z.infer<
  typeof LLMJudgeDetailsThreadFormSchema
>;

export type LLMJudgeDetailsSpanFormType = z.infer<
  typeof LLMJudgeDetailsSpanFormSchema
>;

export type EvaluationRuleFormType = z.infer<typeof EvaluationRuleFormSchema>;

const convertLLMToProviderMessages = (
  messages: LLMMessage[],
): ProviderMessageType[] =>
  messages.map(({ content, ...rest }) => {
    const base: ProviderMessageType = {
      ...rest,
      content,
      role: rest.role.toUpperCase() as LLM_MESSAGE_ROLE,
    };

    if (typeof content === "string") {
      return { ...base, content };
    } else if (Array.isArray(content)) {
      return {
        ...base,
        content: null,
        content_array: content,
      } as unknown as ProviderMessageType;
    }

    return base;
  });

const convertProviderToLLMMessages = (
  messages: ProviderMessageType[],
): LLMMessage[] =>
  messages.map((m) => ({
    ...m,
    role: m.role.toLowerCase() as LLM_MESSAGE_ROLE,
    content: m.content_array ?? m.content ?? "",
    id: generateRandomString(),
  }));

const getReasoningEffortProvider = (model: string) => {
  const provider = getProviderFromModel(model as PROVIDER_MODEL_TYPE);
  return provider === PROVIDER_TYPE.OPEN_AI ||
    provider === PROVIDER_TYPE.OPEN_ROUTER
    ? provider
    : undefined;
};

// An unknown mode (keys still loading) gets the Responses API list, a superset of the Chat Completions
// one: assuming Chat Completions would drop a stored max for good on a save made before the keys load.
const getRuleReasoningEffortOptions = (
  model: string,
  openAiPipelineMode?: OpenAiPipelineMode,
) => {
  const provider = getReasoningEffortProvider(model);
  if (provider === PROVIDER_TYPE.OPEN_AI) {
    return getOpenAIReasoningEffortOptions(
      model as PROVIDER_MODEL_TYPE,
      openAiPipelineMode ?? "responses_api",
    );
  }
  return provider === PROVIDER_TYPE.OPEN_ROUTER
    ? getOpenRouterReasoningEffortOptions(model as PROVIDER_MODEL_TYPE)
    : [];
};

const getPersistedReasoningEffort = (
  model: string,
  customParameters: unknown,
): OpenAIReasoningEffort | undefined => {
  if (!getReasoningEffortProvider(model) || !isPlainObject(customParameters)) {
    return undefined;
  }
  const params = customParameters as Record<string, unknown>;
  const toLevel = (value: unknown) =>
    OPENAI_REASONING_EFFORT_VALUES.find((level) => level === value);
  // Nested first: on the Responses API a stored reasoning object replaces the one built from
  // reasoning_effort, so of two copies the nested one is what the model runs at.
  return (
    toLevel((params.reasoning as { effort?: unknown } | undefined)?.effort) ??
    toLevel(params.reasoning_effort)
  );
};

const withOpenAIReasoningEffort = (
  customParameters: Record<string, unknown>,
  effort: OpenAIReasoningEffort | undefined,
): Record<string, unknown> => {
  const rest = omit(customParameters, "reasoning_effort");
  const reasoning = isPlainObject(rest.reasoning)
    ? omit(rest.reasoning as Record<string, unknown>, "effort")
    : undefined;
  // On the Responses API a stored reasoning object replaces the one built from reasoning_effort as a
  // whole, so next to other keys such as summary the effort has to sit inside it to reach the model.
  if (reasoning && !isEmpty(reasoning)) {
    return {
      ...rest,
      reasoning: effort ? { ...reasoning, effort } : reasoning,
    };
  }
  const flat = reasoning ? omit(rest, "reasoning") : rest;
  return effort ? { ...flat, reasoning_effort: effort } : flat;
};

const withReasoningEffort = (
  model: string,
  customParameters: Record<string, unknown>,
  effort: OpenAIReasoningEffort | undefined,
): Record<string, unknown> => {
  if (getReasoningEffortProvider(model) === PROVIDER_TYPE.OPEN_AI) {
    return withOpenAIReasoningEffort(customParameters, effort);
  }
  // Rebuilding a non-object reasoning would hide the 400 OpenRouter gives the malformed value.
  if (
    customParameters.reasoning != null &&
    !isPlainObject(customParameters.reasoning)
  ) {
    return customParameters;
  }
  // OpenRouter also takes a flat reasoning_effort, and answers 400 when it differs from reasoning.effort.
  const rest = omit(customParameters, "reasoning_effort");
  const reasoning = omit(
    (rest.reasoning ?? {}) as Record<string, unknown>,
    "effort",
  );
  const nextReasoning = effort ? { ...reasoning, effort } : reasoning;
  return isEmpty(nextReasoning)
    ? omit(rest, "reasoning")
    : { ...rest, reasoning: nextReasoning };
};

export const updateConfigForModelChange = <
  T extends {
    thinkingEffort?: AnthropicThinkingEffort;
    reasoningEffort?: OpenAIReasoningEffort;
    custom_parameters?: Record<string, unknown> | null;
  },
>(
  config: T,
  previous: { model: string; provider: COMPOSED_PROVIDER_TYPE | "" },
  next: { model: PROVIDER_MODEL_TYPE; provider: COMPOSED_PROVIDER_TYPE },
  openAiPipelineMode?: OpenAiPipelineMode,
): T => {
  const adjusted =
    updateProviderConfig(config, {
      ...next,
      openAiPipelineMode,
      previousModel: previous.model as PROVIDER_MODEL_TYPE,
    }) ?? config;

  if (previous.provider && previous.provider !== next.provider) {
    return adjusted.custom_parameters == null
      ? adjusted
      : { ...adjusted, custom_parameters: null };
  }

  if (previous.model === next.model) {
    return adjusted;
  }

  // updateProviderConfig leaves custom_parameters alone because opening a rule must keep the effort
  // stored for a Claude model with no row. On a switch that copy belongs to the previous model; the
  // flat thinkingEffort, already fitted to the next model, is what carries the user's choice. The
  // same goes for a Gemini level nested under thinking and an OpenAI or OpenRouter effort: left in,
  // the save would send the old level while the form shows the new one.
  let customParameters = adjusted.custom_parameters;
  if (
    previous.provider &&
    parseComposedProviderType(previous.provider) === PROVIDER_TYPE.ANTHROPIC &&
    has(customParameters, ["output_config", "effort"])
  ) {
    customParameters = withThinkingEffort(customParameters, undefined) ?? null;
  }
  if (
    getThinkingLevelOptions(previous.model as PROVIDER_MODEL_TYPE).length > 0 &&
    has(customParameters, ["thinking", "level"])
  ) {
    customParameters = withoutNestedThinkingLevel(
      customParameters as Record<string, unknown>,
    );
  }
  if (
    customParameters &&
    getRuleReasoningEffortOptions(previous.model).length > 0 &&
    getPersistedReasoningEffort(previous.model, customParameters)
  ) {
    const rest = withReasoningEffort(
      previous.model,
      customParameters,
      undefined,
    );
    customParameters = isEmpty(rest) ? null : rest;
  }

  return customParameters === adjusted.custom_parameters
    ? adjusted
    : { ...adjusted, custom_parameters: customParameters };
};

const withoutNestedThinkingLevel = (
  customParameters: Record<string, unknown>,
): Record<string, unknown> | null => {
  const thinking = omit(
    customParameters.thinking as Record<string, unknown>,
    "level",
  );
  const rest = isEmpty(thinking)
    ? omit(customParameters, "thinking")
    : { ...customParameters, thinking };
  return isEmpty(rest) ? null : rest;
};

export const convertLLMJudgeObjectToLLMJudgeData = (data: LLMJudgeObject) => {
  const model = data.model?.name ?? "";
  const persistedCustomParameters = data.model?.custom_parameters ?? null;
  const thinking = (
    persistedCustomParameters as { thinking?: { level?: unknown } } | null
  )?.thinking;
  const persistedEffort = getNestedThinkingEffort(persistedCustomParameters);
  const rawConfig = {
    temperature: data.model?.temperature,
    seed: data.model?.seed ?? null,
    custom_parameters: persistedCustomParameters,
    thinkingLevel:
      typeof thinking?.level === "string"
        ? (thinking.level as GeminiThinkingLevel)
        : undefined,
    thinkingEffort: ANTHROPIC_THINKING_EFFORT_VALUES.find(
      (e) => e === persistedEffort,
    ),
    reasoningEffort: getPersistedReasoningEffort(
      model,
      persistedCustomParameters,
    ),
  };
  const config = model
    ? (updateProviderConfig(rawConfig, {
        model: model as PROVIDER_MODEL_TYPE,
        provider: getProviderFromModel(
          model as PROVIDER_MODEL_TYPE,
        ) as COMPOSED_PROVIDER_TYPE,
      }) ?? rawConfig)
    : rawConfig;
  return {
    model,
    // Jev rules saved before api existed have none; give them one so that switching the model keeps the Decisions API.
    api:
      data.model?.api ??
      (isDecisionModel(model) ? ("decisions" as const) : undefined),
    config,
    template: LLM_JUDGE.custom,
    messages: convertProviderToLLMMessages(data.messages),
    variables: data.variables ?? {},
    parsingVariablesError: false,
    schema: data.schema,
    maxCostUsd: data.max_cost_usd ?? null,
  };
};

export const convertLLMJudgeDataToLLMJudgeObject = (
  data:
    | LLMJudgeDetailsTraceFormType
    | LLMJudgeDetailsThreadFormType
    | LLMJudgeDetailsSpanFormType,
  openAiPipelineMode?: OpenAiPipelineMode,
) => {
  const {
    temperature,
    seed,
    custom_parameters,
    thinkingLevel,
    thinkingEffort,
    reasoningEffort,
  } = data.config;
  const model: LLMJudgeObject["model"] = {
    name: data.model as PROVIDER_MODEL_TYPE,
  };

  if (isDecisionModel(data.model, data.api)) {
    return {
      model: { ...model, api: "decisions" },
      messages: convertLLMToProviderMessages(data.messages),
      variables: data.variables,
      schema: data.schema,
      max_cost_usd: null,
    };
  }

  // This path never reaches sanitizeConfigForRequest, so the capability check belongs here: the form
  // keeps a temperature the user set on another model, and the providers that take none reject it at
  // scoring time. The resolver answers whether this model takes one; the value stays the user's, so
  // a rule that never had a temperature does not gain the resolver's default.
  // Asked without the effort: the judge leaves the temperature out for as long as Claude thinks, and
  // keeping it in the rule brings it back when the effort goes back to Off.
  const { temperature: resolvedTemperature } = resolveSamplingParams(
    data.model as PROVIDER_MODEL_TYPE,
    { temperature },
  );

  if (temperature != null && resolvedTemperature != null) {
    model.temperature = temperature;
  }

  if (seed != null) {
    model.seed = seed;
  }

  const persistedThinking = (
    (custom_parameters ?? {}) as Record<string, unknown>
  ).thinking as Record<string, unknown> | undefined;

  const levelLeftToModel = leavesThinkingToModel(
    data.model as PROVIDER_MODEL_TYPE,
    thinkingLevel,
  );
  const thinkingCustomParameters =
    thinkingLevel != null &&
    !levelLeftToModel &&
    getThinkingLevelOptions(data.model as PROVIDER_MODEL_TYPE).some(
      (o) => o.value === thinkingLevel,
    )
      ? {
          thinking: {
            ...omit(persistedThinking ?? {}, "budget_tokens"),
            level: thinkingLevel,
          },
        }
      : undefined;

  const persistedCustomParameters = (custom_parameters ?? {}) as Record<
    string,
    unknown
  >;
  const formRejectedItsLevel =
    thinkingLevel != null && !levelLeftToModel && !thinkingCustomParameters;
  const formLeavesLevelToModel =
    levelLeftToModel &&
    getThinkingLevelOptions(data.model as PROVIDER_MODEL_TYPE).length > 0;
  let otherCustomParameters = persistedCustomParameters;
  if (thinkingCustomParameters || formRejectedItsLevel) {
    otherCustomParameters = omit(persistedCustomParameters, "thinking");
  } else if (formLeavesLevelToModel) {
    otherCustomParameters =
      withoutThinkingAmount(persistedCustomParameters) ?? {};
  }

  const mergedCustomParameters = {
    ...otherCustomParameters,
    ...thinkingCustomParameters,
  };

  const formEffort = getAnthropicThinkingEffortOptions(
    data.model as PROVIDER_MODEL_TYPE,
  ).some((o) => o.value === thinkingEffort)
    ? thinkingEffort
    : undefined;
  // A model with no levels to offer is one the form shows no effort for, so a stored one (an
  // SDK-made rule, a model this build does not know yet) is sent as it is. A level the key's mode
  // refuses (max on Chat Completions) is one the panel shows as the default, so it is not saved.
  const reasoningEffortOptions = getRuleReasoningEffortOptions(
    data.model,
    openAiPipelineMode,
  );
  const finalCustomParameters =
    getProviderFromModel(data.model as PROVIDER_MODEL_TYPE) ===
    PROVIDER_TYPE.ANTHROPIC
      ? withThinkingEffort(
          mergedCustomParameters,
          knowsAnthropicEffortLevels(data.model as PROVIDER_MODEL_TYPE)
            ? formEffort
            : getNestedThinkingEffort(mergedCustomParameters),
        )
      : reasoningEffortOptions.length > 0
        ? withReasoningEffort(
            data.model,
            mergedCustomParameters,
            reasoningEffortOptions.some((o) => o.value === reasoningEffort)
              ? reasoningEffort
              : undefined,
          )
        : mergedCustomParameters;

  if (finalCustomParameters && Object.keys(finalCustomParameters).length > 0) {
    model.custom_parameters = finalCustomParameters;
  }

  return {
    model,
    messages: convertLLMToProviderMessages(data.messages),
    variables: data.variables,
    schema: data.schema,
    max_cost_usd: data.maxCostUsd ?? null,
  };
};
