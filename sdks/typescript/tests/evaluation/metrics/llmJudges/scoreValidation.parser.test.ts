import { describe, it, expect } from "vitest";
import { parseModelOutput as parseHallucination } from "@/evaluation/metrics/llmJudges/hallucination/parser";
import { parseModelOutput as parseAnswerRelevance } from "@/evaluation/metrics/llmJudges/answerRelevance/parser";
import { parseModelOutput as parseModeration } from "@/evaluation/metrics/llmJudges/moderation/parser";
import { parseModelOutput as parseUsefulness } from "@/evaluation/metrics/llmJudges/usefulness/parser";
import { parseModelOutputString as parseGEval } from "@/evaluation/metrics/llmJudges/gEval/parser";
import { MetricComputationError } from "@/evaluation/metrics/errors";
import { DECIMAL_OR_SPECIAL, toJudgeScore } from "@/evaluation/metrics/llmJudges/parsingHelpers";

const parsers = [
  ["Hallucination", parseHallucination, "score", 1],
  ["AnswerRelevance", parseAnswerRelevance, "answer_relevance_score", 1],
  ["Moderation", parseModeration, "score", 1],
  ["Usefulness", parseUsefulness, "score", 1],
  ["GEval", parseGEval, "score", 10],
] as const;

describe.each(parsers)(
  "%s parser score validation",
  (_name, parse, key, scale) => {
    const output = (score: unknown) =>
      JSON.stringify({ [key]: score, reason: "r" });

    it.each([[""], [" "], ["\n\t"], [[]], [[0.4]], [{}]])(
      "rejects a non-numeric score %j",
      (score) => {
        expect(() => parse(output(score), "metric")).toThrow(
          MetricComputationError
        );
      }
    );

    it("still accepts a number", () => {
      expect(parse(output(0.4 * scale), "metric").value).toBeCloseTo(0.4);
    });

    it("still accepts a numeric string, with surrounding whitespace", () => {
      expect(parse(output(` ${0.4 * scale} `), "metric").value).toBeCloseTo(
        0.4
      );
    });

    it("still accepts an exponent string", () => {
      expect(parse(output(`${0.4 * scale}e0`), "metric").value).toBeCloseTo(0.4);
    });

    it.each([
      ["0x1"],
      ["0X1"],
      [" 0x1 "],
      ["-0x1"],
      ["+0x1"],
      ["0b1"],
      ["0B1"],
      [" 0b1 "],
      ["-0b1"],
      ["+0b1"],
      ["0o1"],
      ["0O1"],
      [" 0o1 "],
      ["-0o1"],
      ["+0o1"],
    ])("rejects a radix-prefixed score %j", (score) => {
      expect(() => parse(output(score), "metric")).toThrow(
        MetricComputationError
      );
    });
  }
);

describe("toJudgeScore", () => {
  it.each([["1."], [".5"], ["1.5"], ["1.5e-1"], ["1.E1"]])(
    "accepts the decimal form %j",
    (score) => {
      expect(toJudgeScore(score)).toBe(Number(score));
    }
  );

  it("rejects a long run of digits with a bad suffix", () => {
    const score = "0".repeat(50_000) + "x";
    expect(toJudgeScore(score)).toBeNaN();
  });

  it("uses a decimal pattern without overlapping digit quantifiers", () => {
    expect(DECIMAL_OR_SPECIAL.source).not.toContain(String.raw`\d+\.?\d*`);
    expect(DECIMAL_OR_SPECIAL.source).toContain(String.raw`\d+(?:\.\d*)?`);
  });
});
