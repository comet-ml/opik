import { describe, expect, it } from "vitest";

import {
  getCodeArguments,
  getPromptMergeInfo,
  hasInstructionsOnlyInData,
  mergeMessagesIntoPrompt,
  toJudgePrompt,
  withoutEmptySystemPrompt,
} from "./helpers";
import { createJudgePrompt } from "./constants";
import { EVALUATORS_RULE_SCOPE } from "@/types/automations";
import { LLM_MESSAGE_ROLE } from "@/types/llm";

describe("mergeMessagesIntoPrompt", () => {
  it("joins the text of every message into one user message, and keeps the user media", () => {
    expect(
      mergeMessagesIntoPrompt([
        { id: "1", role: LLM_MESSAGE_ROLE.system, content: "You are a judge." },
        {
          id: "2",
          role: LLM_MESSAGE_ROLE.user,
          content: [
            { type: "text", text: "INPUT: {{input}}" },
            { type: "text", text: "OUTPUT: {{output}}" },
            { type: "image_url", image_url: { url: "{{input.image}}" } },
          ],
        },
        { id: "3", role: LLM_MESSAGE_ROLE.assistant, content: "" },
      ]),
    ).toEqual([
      {
        id: "1",
        role: LLM_MESSAGE_ROLE.user,
        content: [
          {
            type: "text",
            text: "You are a judge.\n\nINPUT: {{input}}\nOUTPUT: {{output}}",
          },
          { type: "image_url", image_url: { url: "{{input.image}}" } },
        ],
      },
    ]);
  });
});

describe("toJudgePrompt", () => {
  it("puts the system messages in the system prompt and the rest in the user prompt", () => {
    expect(
      toJudgePrompt([
        { id: "1", role: LLM_MESSAGE_ROLE.system, content: "You are a judge." },
        {
          id: "2",
          role: LLM_MESSAGE_ROLE.user,
          content: [
            { type: "text", text: "INPUT: {{input}}" },
            { type: "image_url", image_url: { url: "{{input.image}}" } },
          ],
        },
        { id: "3", role: LLM_MESSAGE_ROLE.system, content: "Be strict." },
        { id: "4", role: LLM_MESSAGE_ROLE.user, content: "OUTPUT: {{output}}" },
      ]),
    ).toEqual([
      {
        id: "rule-system-prompt",
        role: LLM_MESSAGE_ROLE.system,
        content: "You are a judge.\n\nBe strict.",
      },
      {
        id: "rule-prompt",
        role: LLM_MESSAGE_ROLE.user,
        content: [
          { type: "text", text: "INPUT: {{input}}\n\nOUTPUT: {{output}}" },
          { type: "image_url", image_url: { url: "{{input.image}}" } },
        ],
      },
    ]);
  });

  it("leaves the system prompt empty for a rule saved as one user prompt", () => {
    expect(
      toJudgePrompt([
        { id: "1", role: LLM_MESSAGE_ROLE.user, content: "Is {{output}} ok?" },
      ]),
    ).toEqual([
      { id: "rule-system-prompt", role: LLM_MESSAGE_ROLE.system, content: "" },
      {
        id: "rule-prompt",
        role: LLM_MESSAGE_ROLE.user,
        content: "Is {{output}} ok?",
      },
    ]);
  });
});

describe("withoutEmptySystemPrompt", () => {
  it("drops a blank system prompt and keeps a written one", () => {
    const userPrompt = {
      id: "2",
      role: LLM_MESSAGE_ROLE.user,
      content: "OUTPUT: {{output}}",
    };
    const systemPrompt = {
      id: "1",
      role: LLM_MESSAGE_ROLE.system,
      content: "You are a judge.",
    };

    expect(
      withoutEmptySystemPrompt([
        { ...systemPrompt, content: " \n" },
        userPrompt,
      ]),
    ).toEqual([userPrompt]);
    expect(withoutEmptySystemPrompt([systemPrompt, userPrompt])).toEqual([
      systemPrompt,
      userPrompt,
    ]);
  });
});

describe("getPromptMergeInfo", () => {
  it.each([
    [
      "one system and one user message",
      [LLM_MESSAGE_ROLE.system, LLM_MESSAGE_ROLE.user],
      null,
    ],
    ["one user message", [LLM_MESSAGE_ROLE.user], null],
    [
      "two user messages",
      [LLM_MESSAGE_ROLE.system, LLM_MESSAGE_ROLE.user, LLM_MESSAGE_ROLE.user],
      { mergedMessageCount: 3, hasSystemMedia: false },
    ],
    [
      "two system messages",
      [LLM_MESSAGE_ROLE.system, LLM_MESSAGE_ROLE.system, LLM_MESSAGE_ROLE.user],
      { mergedMessageCount: 3, hasSystemMedia: false },
    ],
  ])("for %s", (_label, roles, expected) => {
    expect(
      getPromptMergeInfo(
        roles.map((role, index) => ({ id: `${index}`, role, content: "text" })),
      ),
    ).toEqual(expected);
  });

  it("reports media in a system message even when nothing is merged", () => {
    expect(
      getPromptMergeInfo([
        {
          id: "1",
          role: LLM_MESSAGE_ROLE.system,
          content: [
            { type: "text", text: "You are a judge." },
            { type: "image_url", image_url: { url: "{{input.image}}" } },
          ],
        },
        { id: "2", role: LLM_MESSAGE_ROLE.user, content: "{{output}}" },
      ]),
    ).toEqual({ mergedMessageCount: 0, hasSystemMedia: true });
  });
});

describe("getCodeArguments", () => {
  it("keeps saved mappings, maps known names to themselves, skips optional unknowns and reports required unknowns", () => {
    expect(
      getCodeArguments(
        "class M:\n    def score(self, question, output, answer, threshold: float = 0.5, **kw):\n        pass",
        EVALUATORS_RULE_SCOPE.trace,
        { question: "input.question" },
      ),
    ).toEqual({
      arguments: { question: "input.question", output: "output" },
      unknownArguments: ["answer"],
      parsingError: false,
    });
  });

  it("ignores comments in the signature", () => {
    expect(
      getCodeArguments(
        "class M:\n    def score(\n        self,\n        input,  # user question (raw)\n        output,  # model answer\n        **kw,\n    ):\n        pass",
        EVALUATORS_RULE_SCOPE.trace,
      ),
    ).toEqual({
      arguments: { input: "input", output: "output" },
      unknownArguments: [],
      parsingError: false,
    });
  });
});

describe("hasInstructionsOnlyInData", () => {
  it.each([
    ["a blank trace judge's data", "INPUT:\n{{input}}\n\nOUTPUT:\n{{output}}"],
    ["a thread judge's data", "CONVERSATION:\n{{context}}"],
    [
      "labels beside their variables",
      "QUESTION: {{input}}\nANSWER: {{output}}",
    ],
    ["a short lead-in label", "Here is the trace:\n{{trace}}"],
    [
      "JSON around the variables",
      '{"question": {{input}}, "answer": {{output}}}',
    ],
  ])("is false for %s", (_, data) => {
    expect(hasInstructionsOnlyInData(createJudgePrompt("", data))).toBe(false);
  });

  it.each([
    [
      "an old single-prompt rule",
      "You are an impartial AI judge. Evaluate if the output addresses the input.\n\nINPUT:\n{{input}}",
    ],
    [
      "instructions after the data",
      "OUTPUT:\n{{output}}\n\nReturn true if the output above is polite.",
    ],
    [
      "a variable inside a sentence",
      "Is {{output}} a correct answer to {{input}}?",
    ],
  ])("is true for %s", (_, data) => {
    expect(hasInstructionsOnlyInData(createJudgePrompt("", data))).toBe(true);
  });

  it("reads the text parts of data with media", () => {
    expect(
      hasInstructionsOnlyInData(
        createJudgePrompt("", [
          {
            type: "text",
            text: "Judge whether the image matches the caption.\n{{input}}",
          },
          { type: "image_url", image_url: { url: "{{input.image}}" } },
        ]),
      ),
    ).toBe(true);
  });

  it("is false once the instructions have text", () => {
    expect(
      hasInstructionsOnlyInData(
        createJudgePrompt(
          "Judge the answer.",
          "You are an impartial AI judge.\n{{input}}",
        ),
      ),
    ).toBe(false);
  });
});
