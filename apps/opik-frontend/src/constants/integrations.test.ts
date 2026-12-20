import { describe, expect, it } from "vitest";

import pydanticAICode from "@/integrations/integration-scripts/PydanticAI.py?raw";
import smolagentsCode from "@/integrations/integration-scripts/Smolagents.py?raw";
import vercelAICode from "@/integrations/integration-scripts/VercelAI.py?raw";
import evaluatePromptsCode from "@/v2/pages-shared/onboarding/EvaluationExamples/evaluation-scripts/EvaluatePrompts.py?raw";
import { INTEGRATIONS } from "./integrations";

// Checked against OpenAI's deprecations page on 2026-12-20.
const RETIRED_MODELS = [
  "gpt-3.5-turbo",
  "gpt-4o",
  "gpt-4o-mini",
  "gpt-4",
  "gpt-5-mini",
];
const CURRENT_MODEL = "gpt-6-luna";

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
  [ONBOARDING_SNIPPET, evaluatePromptsCode],
];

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

  it.each(ALL_SNIPPETS)("%s should not name a retired model", (_, code) => {
    RETIRED_MODELS.forEach((model) => {
      const escapedModel = model.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      expect(code).not.toMatch(
        new RegExp(`(?<![\\w.-])${escapedModel}(?![\\w.-])`),
      );
    });
  });
});
