import { describe, expect, it } from "vitest";
import { z } from "zod";
import { z as z4 } from "zod/v4";
import { IsJson, RegexMatch } from "opik";
import { validateRequiredArguments } from "@/evaluation/metrics/argumentsValidator";
import { BaseMetric } from "@/evaluation/metrics/BaseMetric";
import { Hallucination } from "@/evaluation/metrics/llmJudges/hallucination";
import { OpikBaseModel } from "@/evaluation/models/OpikBaseModel";
import { EvaluationScoreResult } from "@/evaluation/types";

class MockModel extends OpikBaseModel {
  constructor() {
    super("mock-model");
  }

  async generateString(): Promise<string> {
    return '{"score": 0, "reason": "ok"}';
  }

  async generateProviderResponse(): Promise<unknown> {
    return {};
  }
}

class SchemaMetric extends BaseMetric {
  constructor(public validationSchema: z.ZodObject<z.ZodRawShape>) {
    super("schema_metric", false);
  }

  async score(): Promise<EvaluationScoreResult> {
    return { name: this.name, value: 1 };
  }
}

describe("validateRequiredArguments with optional arguments", () => {
  it("accepts RegexMatch input without flags", () => {
    expect(() =>
      validateRequiredArguments(new RegexMatch(), {
        output: "abc",
        pattern: "b",
      })
    ).not.toThrow();
  });

  it("accepts Hallucination input without context", () => {
    const metric = new Hallucination({
      model: new MockModel(),
      trackMetric: false,
    });

    expect(() =>
      validateRequiredArguments(metric, { input: "q", output: "a" })
    ).not.toThrow();
  });

  it("accepts an optional key set to undefined", () => {
    expect(() =>
      validateRequiredArguments(new RegexMatch(), {
        output: "abc",
        pattern: "b",
        flags: undefined,
      })
    ).not.toThrow();
  });

  it("still rejects a missing required key", () => {
    expect(() =>
      validateRequiredArguments(new RegexMatch(), { output: "abc" })
    ).toThrow(/missing required arguments: pattern\./);
  });

  it("still rejects a missing required key that accepts any value", () => {
    expect(() => validateRequiredArguments(new IsJson(), {})).toThrow(
      /missing required arguments: output\./
    );
  });

  it("accepts a missing optional key in a Zod 4 schema", () => {
    const metric = new SchemaMetric(
      z4.object({
        output: z4.string(),
        hint: z4.string().optional(),
      }) as unknown as z.ZodObject<z.ZodRawShape>
    );

    expect(() =>
      validateRequiredArguments(metric, { output: "abc" })
    ).not.toThrow();
    expect(() => validateRequiredArguments(metric, {})).toThrow(
      /missing required arguments: output\./
    );
  });
});
