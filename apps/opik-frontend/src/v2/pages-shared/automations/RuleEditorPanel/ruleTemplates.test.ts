import { describe, expect, it } from "vitest";

import {
  findSelectedTemplate,
  isBlankContent,
} from "@/v2/pages-shared/automations/RuleEditorPanel/ruleTemplates";
import { toJudgePrompt } from "@/v2/pages-shared/automations/RuleEditorPanel/helpers";
import {
  createInitialRulePrompt,
  getDefaultJudgeData,
} from "@/v2/pages-shared/automations/RuleEditorPanel/constants";
import { DECISION_MODEL_TEMPLATE_OPTIONS } from "@/v2/pages-shared/automations/RuleEditorPanel/decisionModelTemplates";
import { getJudgeTemplateOptions } from "@/v2/pages-shared/automations/RuleEditorPanel/judgeTemplates";
import {
  EVALUATORS_RULE_SCOPE,
  UI_EVALUATORS_RULE_TYPE,
} from "@/types/automations";
import { LLM_MESSAGE_ROLE } from "@/types/llm";

describe("findSelectedTemplate", () => {
  const supportReply = DECISION_MODEL_TEMPLATE_OPTIONS.find(
    (option) => option.label === "Support reply",
  )!;

  it("matches a template whatever the main score name, and stops matching after an edit", () => {
    const content = {
      messages: supportReply.template.messages,
      schema: supportReply.template.schema.map((question, index) =>
        index === 0 ? { ...question, name: "My rule" } : question,
      ),
    };

    expect(
      findSelectedTemplate(
        content,
        DECISION_MODEL_TEMPLATE_OPTIONS,
        UI_EVALUATORS_RULE_TYPE.decision_model,
      ),
    ).toBe(supportReply);

    expect(
      findSelectedTemplate(
        { ...content, schema: content.schema.slice(0, 2) },
        DECISION_MODEL_TEMPLATE_OPTIONS,
        UI_EVALUATORS_RULE_TYPE.decision_model,
      ),
    ).toBeUndefined();
  });

  it("still matches a judge template after the save clears the main score description", () => {
    const options = getJudgeTemplateOptions(EVALUATORS_RULE_SCOPE.trace);
    const hallucination = options.find(
      (option) => option.label === "Hallucination",
    )!;
    const [mainScore, ...scores] = hallucination.template.schema;

    expect(
      findSelectedTemplate(
        {
          messages: hallucination.template.messages,
          schema: [{ ...mainScore, description: "" }, ...scores],
        },
        options,
        UI_EVALUATORS_RULE_TYPE.llm_judge,
      ),
    ).toBe(hallucination);
  });
});

describe("judge templates", () => {
  const scopes = Object.values(EVALUATORS_RULE_SCOPE);

  it.each(scopes)(
    "keep the instructions in the system prompt and only the data in the user prompt, on %s scope",
    (scope) => {
      getJudgeTemplateOptions(scope).forEach(({ template }) => {
        const [systemPrompt, userPrompt] = template.messages;
        expect(template.messages.map(({ role }) => role)).toEqual([
          LLM_MESSAGE_ROLE.system,
          LLM_MESSAGE_ROLE.user,
        ]);
        expect(systemPrompt.content).not.toMatch(/\{\{/);
        expect(userPrompt.content).toMatch(/^[A-Z#][^\n]*\n\{\{\w+\}\}/);
      });
    },
  );

  it("still match after a saved rule is read back into the editor", () => {
    const options = getJudgeTemplateOptions(EVALUATORS_RULE_SCOPE.trace);
    const moderation = options.find((option) => option.label === "Moderation")!;

    expect(
      findSelectedTemplate(
        {
          messages: toJudgePrompt(moderation.template.messages),
          schema: moderation.template.schema,
        },
        options,
        UI_EVALUATORS_RULE_TYPE.llm_judge,
      ),
    ).toBe(moderation);
  });

  it.each(scopes)(
    "start blank with an empty system prompt, on %s scope",
    (scope) => {
      const messages = createInitialRulePrompt(
        UI_EVALUATORS_RULE_TYPE.llm_judge,
        scope,
      );

      expect(messages[0]).toMatchObject({
        role: LLM_MESSAGE_ROLE.system,
        content: "",
      });
      expect(
        isBlankContent(
          {
            messages: toJudgePrompt(messages),
            schema: getDefaultJudgeData(UI_EVALUATORS_RULE_TYPE.llm_judge)[
              scope
            ].schema,
          },
          UI_EVALUATORS_RULE_TYPE.llm_judge,
          scope,
        ),
      ).toBe(true);
    },
  );
});
