import { describe, expect, it } from "vitest";

import { convertToStandardSignature } from "./codeSignature";
import { EVALUATORS_RULE_SCOPE } from "@/types/automations";

describe("convertToStandardSignature", () => {
  it("replaces mapped parameters with standard ones and reads the mapped paths in the body", () => {
    const code = [
      "class M(base_metric.BaseMetric):",
      "    def score(",
      "        self, question, input, tag, spans, threshold: float = 0.5",
      "    ) -> score_result.ScoreResult:",
      "",
      "        return score_result.ScoreResult(value=1, name=self.name)",
    ].join("\n");

    expect(
      convertToStandardSignature(code, EVALUATORS_RULE_SCOPE.trace, {
        question: "input.messages[0].content",
        input: "metadata.user",
        tag: "production",
        spans: "spans",
      }),
    ).toBe(
      [
        "import json",
        "class M(base_metric.BaseMetric):",
        "    def score(self, input, metadata=None, spans=None, threshold: float = 0.5) -> score_result.ScoreResult:",
        '        question = json.loads(input)["messages"][0]["content"]',
        '        tag = "production"',
        '        input = json.loads(metadata)["user"]',
        "",
        "        return score_result.ScoreResult(value=1, name=self.name)",
      ].join("\n"),
    );
  });

  it("reads a parameter named spans from its mapped path on span scope", () => {
    const code = [
      "class M(base_metric.BaseMetric):",
      "    def score(self, spans):",
      "        return score_result.ScoreResult(value=1, name=self.name)",
    ].join("\n");

    expect(
      convertToStandardSignature(code, EVALUATORS_RULE_SCOPE.span, {
        spans: "metadata.spans",
      }),
    ).toBe(
      [
        "import json",
        "class M(base_metric.BaseMetric):",
        "    def score(self, metadata=None):",
        '        spans = json.loads(metadata)["spans"]',
        "        return score_result.ScoreResult(value=1, name=self.name)",
      ].join("\n"),
    );
  });

  it("adds the json import after future imports", () => {
    const code = [
      '"""Metric docs."""',
      "from __future__ import annotations",
      "class M(base_metric.BaseMetric):",
      "    def score(self, question):",
      "        return score_result.ScoreResult(value=1, name=self.name)",
    ].join("\n");

    expect(
      convertToStandardSignature(code, EVALUATORS_RULE_SCOPE.trace, {
        question: "input.question",
      }),
    ).toBe(
      [
        '"""Metric docs."""',
        "from __future__ import annotations",
        "import json",
        "class M(base_metric.BaseMetric):",
        "    def score(self, input):",
        '        question = json.loads(input)["question"]',
        "        return score_result.ScoreResult(value=1, name=self.name)",
      ].join("\n"),
    );
  });

  it("keeps the literal value of another parameter mapped to spans", () => {
    const code = [
      "class M(base_metric.BaseMetric):",
      "    def score(self, all_spans):",
      "        return score_result.ScoreResult(value=1, name=self.name)",
    ].join("\n");

    expect(
      convertToStandardSignature(code, EVALUATORS_RULE_SCOPE.trace, {
        all_spans: "spans",
      }),
    ).toBe(
      [
        "class M(base_metric.BaseMetric):",
        "    def score(self):",
        '        all_spans = "spans"',
        "        return score_result.ScoreResult(value=1, name=self.name)",
      ].join("\n"),
    );
  });

  it("drops signature comments when it puts the parameters on one line", () => {
    const code = [
      "class M(base_metric.BaseMetric):",
      "    def score(",
      "        self,",
      "        question,  # 1) the user's question",
      "        threshold: float = 0.5,  # pass mark",
      "        **ignored_kwargs,",
      "    ):",
      "        return score_result.ScoreResult(value=1, name=self.name)",
    ].join("\n");

    expect(
      convertToStandardSignature(code, EVALUATORS_RULE_SCOPE.trace, {
        question: "input",
      }),
    ).toBe(
      [
        "class M(base_metric.BaseMetric):",
        "    def score(self, input, threshold: float = 0.5, **ignored_kwargs):",
        "        question = input",
        "        return score_result.ScoreResult(value=1, name=self.name)",
      ].join("\n"),
    );
  });
});
