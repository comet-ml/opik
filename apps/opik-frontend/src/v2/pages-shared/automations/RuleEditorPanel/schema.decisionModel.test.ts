import { describe, expect, it } from "vitest";

import {
  convertLLMJudgeDataToLLMJudgeObject,
  convertLLMJudgeObjectToLLMJudgeData,
  LLMJudgeDetailsSpanFormSchema,
  LLMJudgeDetailsThreadFormSchema,
  LLMJudgeDetailsTraceFormSchema,
} from "./schema";
import { getRuleUIType } from "./helpers";
import {
  EVALUATORS_RULE_TYPE,
  EvaluatorsRule,
  LLMJudgeObject,
  UI_EVALUATORS_RULE_TYPE,
} from "@/types/automations";
import {
  LLM_JUDGE,
  LLM_MESSAGE_ROLE,
  LLM_SCHEMA_TYPE,
  LLMMessage,
} from "@/types/llm";

const DECISION_MODEL = "~typesafe/jev-latest";
const LUNA_MODEL = "gpt-6-luna";

const userMessage = (content: string): LLMMessage => ({
  id: content,
  role: LLM_MESSAGE_ROLE.user,
  content,
});

const decisionModelDetails = (overrides: Record<string, unknown> = {}) => ({
  model: DECISION_MODEL,
  config: { temperature: 0.3, seed: 7, custom_parameters: { foo: "bar" } },
  template: LLM_JUDGE.custom,
  messages: [userMessage("Question: {{question}}\nAnswer: {{answer}}")],
  variables: { question: "input.question", answer: "output.answer" },
  schema: [
    {
      name: "answer_relevant",
      type: LLM_SCHEMA_TYPE.BOOLEAN,
      description: "Does the answer respond to the question?",
      unsaved: false,
    },
  ],
  maxCostUsd: 1.5,
  ...overrides,
});

const categoryQuestion = (names: string[]) => ({
  name: "topic",
  type: LLM_SCHEMA_TYPE.CATEGORICAL,
  description: "What is the question about?",
  categories: names.map((name) => ({ name })),
  unsaved: false,
});

const issueMessages = (result: { success: boolean; error?: unknown }) =>
  result.success
    ? []
    : (result.error as { issues: { message: string }[] }).issues.map(
        (issue) => issue.message,
      );

describe("Decision model rule validation", () => {
  it("accepts a rule a decision model can run, on trace and span scope", () => {
    expect(
      LLMJudgeDetailsTraceFormSchema.safeParse(decisionModelDetails()).success,
    ).toBe(true);
    expect(
      LLMJudgeDetailsSpanFormSchema.safeParse(decisionModelDetails()).success,
    ).toBe(true);
  });

  it("rejects non-Boolean scores", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        schema: [
          {
            name: "quality",
            type: LLM_SCHEMA_TYPE.INTEGER,
            description: "Rate it",
            unsaved: false,
          },
        ],
      }),
    );

    expect(issueMessages(result)).toContain(
      "Decision models only support Yes / No and category questions",
    );
  });

  it("accepts a category question with distinct named categories", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        schema: [categoryQuestion(["billing", "other"])],
      }),
    );

    expect(result.success).toBe(true);
  });

  it("rejects category questions without two distinct named categories", () => {
    const issues = (names: string[]) =>
      issueMessages(
        LLMJudgeDetailsTraceFormSchema.safeParse(
          decisionModelDetails({ schema: [categoryQuestion(names)] }),
        ),
      );

    expect(issues(["billing"])).toContain("Add 2 to 50 categories");
    expect(issues(["billing", " "])).toContain("Name the category");
    expect(issues(["billing", "billing"])).toContain(
      "Category names must be unique",
    );
  });

  it("rejects category questions on other models", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        model: "gpt-4o",
        schema: [categoryQuestion(["billing", "other"])],
      }),
    );

    expect(issueMessages(result)).toContain(
      "Category scores need a decision model",
    );
  });

  it("rejects anything but a single user message", () => {
    const withSystemMessage = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        messages: [
          { id: "s", role: LLM_MESSAGE_ROLE.system, content: "Be strict" },
          userMessage("Answer: {{answer}}"),
        ],
        variables: { answer: "output.answer" },
      }),
    );

    expect(issueMessages(withSystemMessage)).toContain(
      "Decision models need exactly one user message",
    );
  });

  it("rejects an empty score list", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({ schema: [] }),
    );

    expect(issueMessages(result)).toContain(
      "Decision models need at least one score",
    );
  });

  it("rejects non-text content, including audio the capability check misses", () => {
    const audio = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        messages: [
          {
            id: "a",
            role: LLM_MESSAGE_ROLE.user,
            content: [
              { type: "text", text: "Answer: {{answer}}" },
              {
                type: "audio_url",
                audio_url: { url: "https://example.com/a.mp3" },
              },
            ],
          },
        ],
        variables: { answer: "output.answer" },
      }),
    );

    expect(issueMessages(audio)).toContain(
      "Decision models only accept text messages",
    );
  });

  it("accepts structured content made only of text parts", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        messages: [
          {
            id: "t",
            role: LLM_MESSAGE_ROLE.user,
            content: [{ type: "text", text: "Answer: {{answer}}" }],
          },
        ],
        variables: { answer: "output.answer" },
      }),
    );

    expect(result.success).toBe(true);
  });

  it("rejects the structure variable of the scope", () => {
    const trace = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        messages: [userMessage("{{trace}}")],
        variables: { trace: "trace" },
      }),
    );
    const span = LLMJudgeDetailsSpanFormSchema.safeParse(
      decisionModelDetails({
        messages: [userMessage("{{span}}")],
        variables: { span: "span" },
      }),
    );

    expect(issueMessages(trace).join()).toContain(
      'Decision models don\'t support the "trace" variable',
    );
    expect(issueMessages(span).join()).toContain(
      'Decision models don\'t support the "span" variable',
    );
  });

  it("still allows the spans list on trace scope", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        messages: [userMessage("Spans: {{spans}}")],
        variables: { spans: "spans" },
      }),
    );

    expect(result.success).toBe(true);
  });

  it("rejects a decision model on thread scope", () => {
    const result = LLMJudgeDetailsThreadFormSchema.safeParse(
      decisionModelDetails({
        messages: [userMessage("{{context}}")],
        variables: {},
      }),
    );

    expect(issueMessages(result)).toContain(
      "Thread rules don't support decision models, choose a trace or span scope",
    );
  });

  it("applies no decision model rules to other models", () => {
    const result = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        model: "gpt-4o",
        schema: [
          {
            name: "quality",
            type: LLM_SCHEMA_TYPE.INTEGER,
            description: "Rate it",
            unsaved: false,
          },
        ],
      }),
    );

    expect(result.success).toBe(true);
  });

  it("applies the decision model rules to gpt-6-luna only on the Decisions API", () => {
    const numericScore = [
      {
        name: "quality",
        type: LLM_SCHEMA_TYPE.INTEGER,
        description: "Rate it",
        unsaved: false,
      },
    ];

    const chatJudge = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({ model: LUNA_MODEL, schema: numericScore }),
    );
    const decisionsJudge = LLMJudgeDetailsTraceFormSchema.safeParse(
      decisionModelDetails({
        model: LUNA_MODEL,
        api: "decisions",
        schema: numericScore,
      }),
    );

    expect(chatJudge.success).toBe(true);
    expect(issueMessages(decisionsJudge)).toContain(
      "Decision models only support Yes / No and category questions",
    );
  });
});

describe("Decision model rule on save", () => {
  it("sends the model name with the Decisions API and no budget", () => {
    const object = convertLLMJudgeDataToLLMJudgeObject(
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      decisionModelDetails() as any,
    );

    expect(object.model).toEqual({ name: DECISION_MODEL, api: "decisions" });
    expect(object.max_cost_usd).toBeNull();
    expect(object.schema).toHaveLength(1);
    expect(object.messages).toEqual([
      expect.objectContaining({
        role: "USER",
        content: "Question: {{question}}\nAnswer: {{answer}}",
      }),
    ]);
  });
});

describe("gpt-6-luna rule on save", () => {
  it("sends the Decisions API for a Decision model rule only", () => {
    const decisionsRule = convertLLMJudgeDataToLLMJudgeObject(
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      decisionModelDetails({ model: LUNA_MODEL, api: "decisions" }) as any,
    );
    const chatRule = convertLLMJudgeDataToLLMJudgeObject(
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      decisionModelDetails({ model: LUNA_MODEL }) as any,
    );

    expect(decisionsRule.model).toEqual({ name: LUNA_MODEL, api: "decisions" });
    expect(chatRule.model.name).toBe(LUNA_MODEL);
    expect(chatRule.model.api).toBeUndefined();
  });
});

describe("Jev rule saved before api existed", () => {
  it("stays a Decision rule when switched to GPT 6 Luna", () => {
    const opened = convertLLMJudgeObjectToLLMJudgeData({
      model: { name: DECISION_MODEL },
      messages: [],
      variables: {},
      schema: [],
    } as unknown as LLMJudgeObject);

    const saved = convertLLMJudgeDataToLLMJudgeObject(
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      { ...opened, model: LUNA_MODEL } as any,
    );

    expect(saved.model).toEqual({ name: LUNA_MODEL, api: "decisions" });
  });
});

describe("Rule type of a saved rule", () => {
  const judgeRule = (model: LLMJudgeObject["model"]) =>
    ({
      type: EVALUATORS_RULE_TYPE.llm_judge,
      code: { model, messages: [], schema: [] },
    }) as unknown as EvaluatorsRule;

  it.each([
    [
      "Jev without api",
      { name: DECISION_MODEL },
      UI_EVALUATORS_RULE_TYPE.decision_model,
    ],
    [
      "Jev with api",
      { name: DECISION_MODEL, api: "decisions" },
      UI_EVALUATORS_RULE_TYPE.decision_model,
    ],
    [
      "gpt-6-luna with api",
      { name: LUNA_MODEL, api: "decisions" },
      UI_EVALUATORS_RULE_TYPE.decision_model,
    ],
    [
      "gpt-6-luna without api",
      { name: LUNA_MODEL },
      UI_EVALUATORS_RULE_TYPE.llm_judge,
    ],
  ])("%s", (_, model, expected) => {
    expect(getRuleUIType(judgeRule(model as LLMJudgeObject["model"]))).toBe(
      expected,
    );
  });
});
