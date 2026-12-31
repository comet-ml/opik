import { describe, expect, it } from "vitest";

import {
  EVAL_TRIGGER_SCOPE,
  EVALUATORS_RULE_TYPE,
  EvaluatorsRule,
  LLMJudgeObject,
} from "@/types/automations";
import { Filter } from "@/types/filters";
import { LLM_MESSAGE_ROLE } from "@/types/llm";
import {
  getFilterLabels,
  getPromptParts,
  getSamplingText,
  getScopeLabel,
  hasSamplingAndFilters,
} from "./helpers";

const makeRule = (overrides: Partial<EvaluatorsRule> = {}) =>
  ({
    id: "r1",
    type: EVALUATORS_RULE_TYPE.llm_judge,
    sampling_rate: 1,
    filters: [],
    ...overrides,
  }) as EvaluatorsRule;

// The API returns filters without id and type.
const savedFilter = (filter: Partial<Filter>) => filter as Filter;

describe("getPromptParts", () => {
  const code = {
    model: { name: "gpt-5.5" },
    messages: [
      { role: LLM_MESSAGE_ROLE.system, content: "Judge the answer." },
      {
        role: LLM_MESSAGE_ROLE.user,
        content: null,
        content_array: [
          { type: "text", text: "Question: {{var_1}}" },
          { type: "image_url", image_url: { url: "{{image}}" } },
        ],
      },
    ],
    variables: { var_1: "input.question", image: "input.image" },
    schema: [],
  } as unknown as LLMJudgeObject;

  it("splits instructions from data and shows the mapped fields, as the editor does", () => {
    expect(getPromptParts(code, false)).toEqual({
      instructions: "Judge the answer.",
      dataToJudge: "Question: {{input.question}}\n{{input.image}}",
    });
  });

  it("shows every message of a decision model as data to judge", () => {
    expect(getPromptParts(code, true)).toEqual({
      instructions: "",
      dataToJudge:
        "Judge the answer.\n\nQuestion: {{input.question}}\n{{input.image}}",
    });
  });
});

describe("getFilterLabels", () => {
  it.each([
    [
      { field: "tags", operator: "contains", value: "prod" },
      "Tags contains prod",
    ],
    [
      { field: "input_json", key: "lang", operator: "=", value: "en" },
      "Input lang = en",
    ],
    [
      { field: "name", operator: "not_contains", value: "test" },
      "Name doesn't contain test",
    ],
    [
      {
        field: "feedback_scores",
        key: "accuracy",
        operator: "is_not_empty",
        value: "",
      },
      "Feedback scores accuracy is not empty",
    ],
    [{ field: "duration", operator: ">", value: "5000" }, "Duration (s) > 5"],
  ] as [Partial<Filter>, string][])("describes %j", (filter, label) => {
    expect(
      getFilterLabels(makeRule({ filters: [savedFilter(filter)] })),
    ).toEqual([label]);
  });
});

describe("run settings", () => {
  it("mentions matching traces only when there are filters", () => {
    const filters = [
      savedFilter({ field: "tags", operator: "contains", value: "prod" }),
    ];

    expect(getSamplingText(makeRule({ sampling_rate: 0.125 }))).toBe(
      "12.5% of traces",
    );
    expect(getSamplingText(makeRule({ sampling_rate: 0.1, filters }))).toBe(
      "10% of matching traces",
    );
  });

  it("says that sampling covers only production traces when experiments are scored too", () => {
    const rule = makeRule({ trigger_scope: EVAL_TRIGGER_SCOPE.both });

    expect(getSamplingText(rule)).toBe("100% of production traces");
  });

  it("hides sampling and filters for rules that run only on experiments", () => {
    expect(hasSamplingAndFilters(makeRule())).toBe(true);
    expect(
      hasSamplingAndFilters(
        makeRule({ trigger_scope: EVAL_TRIGGER_SCOPE.experiment }),
      ),
    ).toBe(false);
  });

  it.each([
    [undefined, "Production traces"],
    [EVAL_TRIGGER_SCOPE.production, "Production traces"],
    [EVAL_TRIGGER_SCOPE.experiment, "Experiment traces"],
    [EVAL_TRIGGER_SCOPE.both, "All traces"],
  ])("names the traces scored for trigger scope %s", (trigger_scope, label) => {
    expect(getScopeLabel(makeRule({ trigger_scope }))).toBe(label);
  });

  it("does not mention experiments for thread and span rules", () => {
    const rule = makeRule({ type: EVALUATORS_RULE_TYPE.thread_llm_judge });

    expect(getScopeLabel(rule)).toBe("Threads");
    expect(getSamplingText(rule)).toBe("100% of threads");
  });
});
