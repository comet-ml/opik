import escapeRegExp from "lodash/escapeRegExp";
import { describe, expect, it } from "vitest";

import { INTEGRATIONS } from "./integrations";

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

const PROVIDER_MODELS: [string, string][] = [
  ["groq", "groq/openai/gpt-oss-20b"],
  ["gemini", "gemini-3.6-flash"],
];

const ALL_INTEGRATION_SNIPPETS: [string, string][] = INTEGRATIONS.map(
  (integration): [string, string] => [
    integration.id,
    integrationCode(integration.id),
  ],
);

// Groq deprecations: https://console.groq.com/docs/deprecations
// llama3-8b-8192 shut down 2025-08-30; llama-3.1-8b-instant shut down
// 2026-08-16 with openai/gpt-oss-20b as its recommended replacement.
// Gemini deprecations: https://ai.google.dev/gemini-api/docs/deprecations
// gemini-2.0-flash-001 shut down 2026-06-01 in favor of gemini-3.6-flash.
const SHUT_DOWN_MODELS = [
  "llama3-8b-8192",
  "llama3-70b-8192",
  "llama-3.1-8b-instant",
  "gemini-2.0-flash-001",
  "gemini-2.0-flash",
];

// Match a quoted model ID, with or without a provider prefix such as
// "groq/", so shorter IDs do not match longer names.
const quotedModelPattern = (model: string): RegExp =>
  new RegExp(`["'](?:[\\w.-]+/)*${escapeRegExp(model)}["']`);

describe("published integration snippets", () => {
  it.each(PROVIDER_MODELS)(
    "%s should name the current provider model",
    (id, model) => {
      expect(integrationCode(id)).toContain(`"${model}"`);
    },
  );

  it.each(ALL_INTEGRATION_SNIPPETS)(
    "%s should not name a shut-down model",
    (_, code) => {
      for (const model of SHUT_DOWN_MODELS) {
        expect(code).not.toMatch(quotedModelPattern(model));
      }
    },
  );
});
