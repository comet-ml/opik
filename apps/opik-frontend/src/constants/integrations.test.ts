import escapeRegExp from "lodash/escapeRegExp";
import { describe, expect, it } from "vitest";

import pydanticAICode from "@/integrations/integration-scripts/PydanticAI.py?raw";
import smolagentsCode from "@/integrations/integration-scripts/Smolagents.py?raw";
import vercelAICode from "@/integrations/integration-scripts/VercelAI.py?raw";
import evaluatePromptsCode from "@/v2/pages-shared/onboarding/EvaluationExamples/evaluation-scripts/EvaluatePrompts.py?raw";
import optimizationDialogCode from "@/v2/pages/OptimizationsPage/AddOptimizationDialog/AddOptimizationDialog.tsx?raw";
import {
  getIntegrationsByCategory,
  INTEGRATIONS,
  TYPESCRIPT_INTEGRATIONS,
} from "./integrations";
import { OPTIMIZATION_DEMO_TEMPLATES } from "./optimizations";

// Checked against OpenAI's deprecations page on 2026-12-28.
const RETIRED_MODELS = [
  "gpt-3.5-turbo",
  "gpt-4o",
  "gpt-4o-mini",
  "gpt-4",
  "gpt-4.1",
  "gpt-4.1-mini",
  "gpt-4.1-nano",
  "gpt-5",
  "gpt-5-mini",
  "gpt-5-nano",
];
const CURRENT_MODEL = "gpt-6-luna";
const CURRENT_LITELLM_MODEL = `openai/${CURRENT_MODEL}`;

const integrationCode = (id: string): string => {
  const integration = INTEGRATIONS.find((item) => item.id === id);
  if (!integration) {
    throw new Error(`Integration "${id}" not found`);
  }
  return [
    integration.code,
    ...(integration.additionalSteps ?? []).map((step) => step.code),
  ].join("\n");
};

const ONBOARDING_SNIPPET = "onboarding/EvaluatePrompts";
const DISABLED_INTEGRATION_SNIPPETS: [string, string][] = [
  ["pydanticai", pydanticAICode],
  ["smolagents", smolagentsCode],
  ["vercel-ai", vercelAICode],
];

const TYPESCRIPT_SNIPPETS = TYPESCRIPT_INTEGRATIONS.map(
  ({ id, code }): [string, string] => [id, code],
);

const OPENAI_MODEL_SNIPPETS: [string, string][] = [
  ...[
    "google-adk",
    "agno",
    "autogen",
    "agentspec",
    "dspy",
    "function-decorators",
    "openai",
    "haystack",
    "litellm",
    "ragas",
    "guardrailsai",
    "openrouter",
    "langchain",
    "llamaindex",
  ].map((id): [string, string] => [id, integrationCode(id)]),
  ...DISABLED_INTEGRATION_SNIPPETS,
  [ONBOARDING_SNIPPET, evaluatePromptsCode],
];

const ALL_SNIPPETS: [string, string][] = [
  ...INTEGRATIONS.map((item): [string, string] => [
    item.id,
    integrationCode(item.id),
  ]),
  ...DISABLED_INTEGRATION_SNIPPETS,
  ...TYPESCRIPT_SNIPPETS,
  [ONBOARDING_SNIPPET, evaluatePromptsCode],
];

it("lists the TypeScript tools only when asked", () => {
  const ids = (withTypeScript?: boolean) =>
    getIntegrationsByCategory("All integrations", withTypeScript).map(
      ({ id }) => id,
    );

  expect(ids()).toEqual(INTEGRATIONS.map(({ id }) => id));
  expect(ids(true).slice(0, 5)).toEqual([
    "function-decorators",
    "openai",
    "anthropic",
    "typescript-sdk",
    "vercel-ai-sdk",
  ]);
  expect(ids(true)).toHaveLength(ids().length + 2);
  expect(INTEGRATIONS[0].title).toBe("Function decorators");
});

describe("published setup snippets", () => {
  it.each(OPENAI_MODEL_SNIPPETS)(
    "%s should name the current OpenAI model",
    (_, code) => {
      expect(code).toContain(CURRENT_MODEL);
    },
  );

  it("ragas should pass the current model to ChatOpenAI", () => {
    expect(integrationCode("ragas")).toContain(
      `ChatOpenAI(model="${CURRENT_MODEL}", reasoning_effort="none")`,
    );
  });

  it("optimizer ChatPrompt snippets should name the current OpenAI model", () => {
    const chatPrompts = optimizationDialogCode.match(
      /ChatPrompt\([\s\S]*?\n\)/g,
    );

    expect(chatPrompts).toHaveLength(4);
    chatPrompts?.forEach((chatPrompt) => {
      expect(chatPrompt).toContain(`model="${CURRENT_LITELLM_MODEL}"`);
    });
  });

  it.each([
    ...ALL_SNIPPETS,
    ...OPTIMIZATION_DEMO_TEMPLATES.map((template): [string, string] => [
      template.id,
      JSON.stringify(template.studio_config),
    ]),
  ])("%s should not name a retired model", (_, code) => {
    RETIRED_MODELS.forEach((model) => {
      expect(code).not.toMatch(
        new RegExp(`(?<![\\w.-])${escapeRegExp(model)}(?![\\w.-])`),
      );
    });
  });
});
