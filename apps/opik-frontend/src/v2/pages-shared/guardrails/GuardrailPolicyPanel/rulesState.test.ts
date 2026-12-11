import { describe, expect, it } from "vitest";

import { GuardrailPolicyRule, GuardrailTypes } from "@/types/guardrails";
import {
  DEFAULT_RULES_STATE,
  RulesState,
  toRulesPayload,
  toRulesState,
  validateRules,
} from "./rulesState";

const withRules = (patch: Partial<RulesState>): RulesState => ({
  ...DEFAULT_RULES_STATE,
  ...patch,
});

const withTopics = (restrictedTopics: string[], allowedTopics: string[]) =>
  withRules({
    [GuardrailTypes.TOPIC]: { enabled: true, restrictedTopics, allowedTopics },
  });

describe("toRulesState", () => {
  it("switches on the stored rules and keeps the others at their defaults", () => {
    const state = toRulesState([
      { type: GuardrailTypes.TOPIC, config: { allowed_topics: ["billing"] } },
    ]);

    expect(state[GuardrailTypes.TOPIC]).toEqual({
      enabled: true,
      restrictedTopics: [],
      allowedTopics: ["billing"],
    });
    expect(state[GuardrailTypes.PII]).toEqual(
      DEFAULT_RULES_STATE[GuardrailTypes.PII],
    );
    expect(state[GuardrailTypes.PROMPT_INJECTION].enabled).toBe(false);
  });
});

describe("custom classifier rules", () => {
  it("reads a prompt rule and a model rule, keeping the other field blank", () => {
    expect(
      toRulesState([
        { type: GuardrailTypes.CUSTOM_CLASSIFIER, config: { prompt: "Spam?" } },
      ])[GuardrailTypes.CUSTOM_CLASSIFIER],
    ).toEqual({ enabled: true, prompt: "Spam?", modelId: "" });
    expect(
      toRulesState([
        { type: GuardrailTypes.CUSTOM_CLASSIFIER, config: { model_id: "m-1" } },
      ])[GuardrailTypes.CUSTOM_CLASSIFIER],
    ).toEqual({ enabled: true, prompt: "", modelId: "m-1" });
  });

  it("opens a model rule as a prompt to write once the deployment says it has no fine-tuning", () => {
    const rules: GuardrailPolicyRule[] = [
      { type: GuardrailTypes.CUSTOM_CLASSIFIER, config: { model_id: "m-1" } },
    ];

    expect(
      toRulesState(rules, false)[GuardrailTypes.CUSTOM_CLASSIFIER],
    ).toEqual({ enabled: true, prompt: "", modelId: "" });
    expect(toRulesState(rules)[GuardrailTypes.CUSTOM_CLASSIFIER].modelId).toBe(
      "m-1",
    );
  });

  it("sends the model when one is picked, otherwise the prompt trimmed", () => {
    const state = (modelId: string) =>
      withRules({
        [GuardrailTypes.CUSTOM_CLASSIFIER]: {
          enabled: true,
          prompt: "  Spam?  ",
          modelId,
        },
      });

    expect(toRulesPayload(state(""))).toEqual([
      { type: GuardrailTypes.CUSTOM_CLASSIFIER, config: { prompt: "Spam?" } },
    ]);
    expect(toRulesPayload(state("m-1"))).toEqual([
      { type: GuardrailTypes.CUSTOM_CLASSIFIER, config: { model_id: "m-1" } },
    ]);
  });

  it.each([
    ["  ", "", "Describe what the check should flag"],
    ["p".repeat(10_001), "", "A prompt can be at most 10,000 characters"],
    ["  ", "m-1", undefined],
  ] as const)("checks prompt %j with model %j", (prompt, modelId, message) => {
    const errors = validateRules(
      withRules({
        [GuardrailTypes.CUSTOM_CLASSIFIER]: {
          enabled: true,
          prompt,
          modelId,
        },
      }),
    );

    expect(errors["customClassifier.prompt"]).toBe(message);
  });
});

describe("toRulesPayload", () => {
  it("sends only the enabled rules and the lists in use, in the canonical order, with topics trimmed", () => {
    const payload = toRulesPayload({
      ...withTopics([" politics ", "", "weather"], [" "]),
      [GuardrailTypes.PROMPT_INJECTION]: { enabled: true },
    });

    expect(payload).toEqual([
      {
        type: GuardrailTypes.TOPIC,
        config: { restricted_topics: ["politics", "weather"] },
      },
      { type: GuardrailTypes.PROMPT_INJECTION, config: {} },
    ]);
  });

  it("round-trips a stored policy's rules", () => {
    const rules: GuardrailPolicyRule[] = [
      { type: GuardrailTypes.PII, config: { entities: ["EMAIL_ADDRESS"] } },
      {
        type: GuardrailTypes.TOPIC,
        config: {
          allowed_topics: ["billing"],
          restricted_topics: ["politics"],
        },
      },
      { type: GuardrailTypes.PROMPT_INJECTION, config: {} },
      { type: GuardrailTypes.CUSTOM_CLASSIFIER, config: { model_id: "m-1" } },
    ];

    expect(toRulesPayload(toRulesState(rules))).toEqual(rules);
  });
});

describe("validateRules", () => {
  it("accepts the defaults, where nothing is switched on", () => {
    expect(validateRules(DEFAULT_RULES_STATE)).toEqual({});
  });

  it("accepts a list of 254 topics of 256 characters each", () => {
    const topics = Array.from({ length: 254 }, (_, index) =>
      `topic ${index} `.padEnd(256, "x"),
    );

    expect(validateRules(withTopics(topics, []))).toEqual({});
  });

  it("accepts restricted and allowed topics together", () => {
    expect(validateRules(withTopics(["politics"], ["billing"]))).toEqual({});
  });

  it("asks for at least one personal data class", () => {
    const errors = validateRules(
      withRules({ [GuardrailTypes.PII]: { enabled: true, entities: [] } }),
    );

    expect(errors["pii.entities"]).toBe(
      "Select at least one category of personal data",
    );
  });

  it.each([
    [[" ", ""], [], "Enter at least one restricted or allowed topic"],
    // The backend's limits, written out: 254 topics per list, 256 characters per topic.
    [
      Array.from({ length: 255 }, (_, index) => `topic ${index}`),
      [],
      "A list can have at most 254 topics",
    ],
    [[], ["a".repeat(257)], "A topic can be at most 256 characters"],
    [
      ["politics", " politics"],
      [],
      "Each topic can appear only once in a list",
    ],
    [["Politics", "politics"], [], "Each topic can appear only once in a list"],
    [
      [],
      ["None of these"],
      '"none of these" is reserved: the check adds it to every list itself',
    ],
    [["Billing"], ["billing"], "A topic cannot be both restricted and allowed"],
  ])(
    "rejects restricted %j with allowed %j",
    (restricted, allowed, message) => {
      const errors = validateRules(withTopics(restricted, allowed));

      expect(errors["topic.topics"]).toBe(message);
    },
  );
});
