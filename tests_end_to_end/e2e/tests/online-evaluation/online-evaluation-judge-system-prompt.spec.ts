import { test, expect } from '@e2e/fixtures';
import { OnlineEvaluationPage } from '@e2e/pom/online-evaluation.page';
import { ensureMockModelAvailable } from '@e2e/pom/model-availability';

const HALLUCINATION_INSTRUCTIONS =
  'Judge whether the final output of the TRACE contains hallucinations.';
const HALLUCINATION_DATA = 'TRACE:\n{{trace}}';
const OLD_INSTRUCTIONS =
  "You are an impartial AI judge. Evaluate if the agent's final output effectively addresses the user's input.";
const OLD_DATA = 'INPUT:\n{{input}}\n\nOUTPUT:\n{{output}}';

test.describe('Online Evaluation — judge system prompt', { tag: ['@t2-cuj', '@area:online-evaluation'] }, () => {
  // Gateways that screen user messages for prompt injection block a judge whose instructions arrive as a
  // user message, so a judge sends its instructions as the system message and only the data as the user one.
  test('A judge template saves its instructions as the system message and only the data as the user message', { tag: ['@cap:online-evaluation.create-llm-judge-rule', '@cap:online-evaluation.edit-rule'] }, async ({
    project,
    backendClient,
    testNamespace,
    page,
    providerKeys,
    automationRulesCleanup,
  }) => {
    const modelDisplayName = await test.step('Provision a mock-gateway judge model', async () =>
      ensureMockModelAvailable(providerKeys, testNamespace),
    );
    const ruleName = `${testNamespace}-system-prompt`;
    const onlineEval = new OnlineEvaluationPage(page);

    await test.step('Create a Hallucination rule from its template in the UI', async () => {
      await onlineEval.goto(project.id);
      await onlineEval.waitForReady();
      await onlineEval.fillAndSubmitCreateRuleLLMJudge({
        name: ruleName,
        template: 'Hallucination',
        modelDisplayName,
      });
      await expect(onlineEval.ruleRow(ruleName)).toBeVisible();
    });

    await test.step('The server holds the instructions as SYSTEM and only the data as USER', async () => {
      const rule = (await backendClient.listAutomationRulesForProject(project.id)).find(
        ({ name }) => name === ruleName,
      );
      expect(rule, 'the rule created in the UI is listed').toBeDefined();
      const messages = await backendClient.getLlmJudgeMessages(rule!.id);
      expect(messages.map(({ role }) => role)).toEqual(['SYSTEM', 'USER']);
      expect(messages[0].content).toContain(HALLUCINATION_INSTRUCTIONS);
      expect(messages[1].content, 'the user message carries no instructions').toBe(HALLUCINATION_DATA);
    });

    await test.step('The editor shows the instructions and the data to judge apart', async () => {
      await onlineEval.openEditRulePanelByName(ruleName);
      expect(await onlineEval.readInstructionsText()).toContain(HALLUCINATION_INSTRUCTIONS);
      expect(await onlineEval.readPromptText()).toBe(HALLUCINATION_DATA);
      await onlineEval.cancelPanel();
    });
  });

  // Rules saved by the previous editor are one user prompt. The editor opens them with empty instructions, and
  // flags the instructions left in the data so the author can move them.
  test('A single-prompt judge flags its instructions, and moving them saves them as the system message', { tag: ['@cap:online-evaluation.edit-rule'] }, async ({
    project,
    backendClient,
    testNamespace,
    page,
    providerKeys,
    automationRulesCleanup,
  }) => {
    const modelDisplayName = await test.step('Provision a mock-gateway judge model', async () =>
      ensureMockModelAvailable(providerKeys, testNamespace),
    );
    const ruleName = `${testNamespace}-single-prompt`;
    const ruleId = await test.step('Seed a judge saved as one user prompt', async () =>
      backendClient.createLlmJudgeRule({
        projectId: project.id,
        name: ruleName,
        messages: [{ role: 'USER', content: `${OLD_INSTRUCTIONS}\n\n${OLD_DATA}` }],
        variables: { input: 'input', output: 'output' },
        enabled: false,
      }),
    );
    const onlineEval = new OnlineEvaluationPage(page);

    await test.step('The editor opens it with the whole prompt in the data, and flags the instructions', async () => {
      await onlineEval.goto(project.id);
      await onlineEval.waitForReady();
      await onlineEval.openEditRulePanelByName(ruleName);
      expect(await onlineEval.readPromptText()).toBe(`${OLD_INSTRUCTIONS}\n\n${OLD_DATA}`);
      await expect(onlineEval.moveInstructionsNotice).toBeVisible();
    });

    await test.step('Moving the instructions clears the notice', async () => {
      await onlineEval.replacePromptText(OLD_DATA);
      await onlineEval.replaceInstructionsText(OLD_INSTRUCTIONS);
      await expect(onlineEval.moveInstructionsNotice).toHaveCount(0);
      await onlineEval.selectJudgeModel(modelDisplayName);
      await onlineEval.submitPanel();
    });

    await test.step('The server holds the instructions as SYSTEM and only the data as USER', async () => {
      const messages = await backendClient.getLlmJudgeMessages(ruleId);
      expect(messages.map(({ role }) => role)).toEqual(['SYSTEM', 'USER']);
      expect(messages[0].content).toBe(OLD_INSTRUCTIONS);
      expect(messages[1].content, 'the user message carries no instructions').toBe(OLD_DATA);
    });
  });
});
