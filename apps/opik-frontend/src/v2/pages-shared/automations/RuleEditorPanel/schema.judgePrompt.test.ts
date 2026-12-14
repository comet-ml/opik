import { describe, expect, it } from "vitest";

import { LLMJudgeDetailsTraceFormSchema } from "./schema";
import { createJudgePrompt } from "./constants";
import { LLM_JUDGE, LLM_SCHEMA_TYPE } from "@/types/llm";

const judgeDetails = (
  systemPrompt: string,
  userPrompt: string,
  variables: Record<string, string>,
) => ({
  model: "gpt-4o",
  config: { temperature: 0, seed: null, custom_parameters: null },
  template: LLM_JUDGE.custom,
  messages: createJudgePrompt(systemPrompt, userPrompt),
  variables,
  schema: [
    {
      name: "Correctness",
      type: LLM_SCHEMA_TYPE.BOOLEAN,
      description: "",
      unsaved: false,
    },
  ],
  maxCostUsd: null,
});

const issues = (result: { success: boolean; error?: unknown }) =>
  result.success
    ? []
    : (
        result.error as {
          issues: { message: string; path: (string | number)[] }[];
        }
      ).issues.map(({ message, path }) => ({ message, path }));

describe("Judge prompt validation", () => {
  it("accepts instructions in the system prompt and the data in the user prompt", () => {
    expect(
      LLMJudgeDetailsTraceFormSchema.safeParse(
        judgeDetails("Is the answer correct?", "OUTPUT:\n{{output}}", {
          output: "output",
        }),
      ).success,
    ).toBe(true);
  });

  it("accepts an empty system prompt", () => {
    expect(
      LLMJudgeDetailsTraceFormSchema.safeParse(
        judgeDetails("", "Is {{output}} correct?", { output: "output" }),
      ).success,
    ).toBe(true);
  });

  it("requires the data to judge", () => {
    expect(
      issues(
        LLMJudgeDetailsTraceFormSchema.safeParse(
          judgeDetails("Is {{output}} correct?", "", { output: "output" }),
        ),
      ),
    ).toEqual([
      {
        message:
          "Data to judge is required. Try {{trace}} to send the whole trace.",
        path: ["messages", 1, "content"],
      },
    ]);
  });

  it("asks for a variable on the user prompt", () => {
    expect(
      issues(
        LLMJudgeDetailsTraceFormSchema.safeParse(
          judgeDetails("Is the answer correct?", "The answer", {}),
        ),
      ),
    ).toEqual([
      {
        message: "Add at least one variable, for example {{input}}",
        path: ["messages", 1, "content"],
      },
    ]);
  });
});
