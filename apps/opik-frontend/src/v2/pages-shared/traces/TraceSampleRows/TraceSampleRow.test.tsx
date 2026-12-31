import React from "react";
import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Trace } from "@/types/traces";
import { formatDate } from "@/lib/date";
import { TooltipProvider } from "@/ui/tooltip";
import TraceSampleRow from "./TraceSampleRow";
import { TraceSampleRowsVariant } from "./styles";

const SHORT_ID = "0190...abc";

const renderRow = (
  input: unknown,
  variant: TraceSampleRowsVariant,
  summary: { summary?: string; isSummaryLoading?: boolean } = {},
) =>
  render(
    <TooltipProvider>
      <TraceSampleRow
        trace={
          {
            id: "0190aaaa-0000-7000-8000-000000000abc",
            input,
            duration: 1900,
            span_count: 6,
            total_estimated_cost: 0.25,
            providers: ["openai"],
            start_time: "2026-10-06T10:00:00Z",
            last_updated_at: "2026-10-06T10:00:02Z",
          } as unknown as Trace
        }
        isActive={false}
        onClick={vi.fn()}
        variant={variant}
        {...summary}
      />
    </TooltipProvider>,
  );

// The API cuts a long input at a fixed length and sends the rest as a string.
const cut = (input: unknown) => JSON.stringify(input).slice(0, 10001);
const LONG_TEXT = "Tulips like cold winters. ".repeat(500);
const SYSTEM_MESSAGE = { role: "system", content: "You are a gardener." };
const QUESTION = "When do I plant tulips?";
const SUMMARY = "User asks when to plant tulip bulbs";

describe("TraceSampleRow", () => {
  it.each([
    ["a field", { question: QUESTION }, QUESTION],
    [
      "the last user message",
      {
        messages: [SYSTEM_MESSAGE, { role: "user", content: QUESTION }],
      },
      QUESTION,
    ],
    [
      "the last user message of a bare list",
      [
        SYSTEM_MESSAGE,
        { role: "user", content: "Hi" },
        { role: "assistant", content: "Hello!" },
        { role: "user", content: QUESTION },
      ],
      QUESTION,
    ],
    [
      "the human message of a bare LangChain list",
      [
        { type: "system", content: "You are a gardener." },
        { type: "human", content: QUESTION },
      ],
      QUESTION,
    ],
    [
      "a [role, text] pair",
      {
        messages: [
          ["system", "You are a gardener."],
          ["user", QUESTION],
        ],
      },
      QUESTION,
    ],
    ["a [human, text] pair", { messages: [["human", QUESTION]] }, QUESTION],
    [
      "a message with one content part",
      {
        messages: [{ role: "user", content: { type: "text", text: QUESTION } }],
        maxTokens: 100,
      },
      QUESTION,
    ],
    [
      "the last user message of an OpenAI Agents input",
      {
        input: [
          { role: "user", content: "Hi" },
          { role: "assistant", content: "Hello!" },
          { role: "user", content: QUESTION },
        ],
      },
      QUESTION,
    ],
    [
      "the last user message of an OpenAI Responses input with content parts",
      {
        model: "gpt-5",
        input: [
          { role: "user", content: "Hi" },
          { role: "assistant", content: "Hello!" },
          { role: "user", content: [{ type: "input_text", text: QUESTION }] },
        ],
      },
      QUESTION,
    ],
    [
      "the last user message of a chat sent as JSON text",
      JSON.stringify({
        messages: [SYSTEM_MESSAGE, { role: "user", content: QUESTION }],
      }),
      QUESTION,
    ],
    ["a plain string", QUESTION, QUESTION],
    [
      "a text that starts with a bracket",
      { question: "[urgent] My tulips are late" },
      "[urgent] My tulips are late",
    ],
    [
      "a text that starts with JSON, in a field",
      { question: '{"order": 12} why does this fail?' },
      '{"order": 12} why does this fail?',
    ],
    [
      "a text that starts with JSON, as the whole input",
      '{"text":"b]"} why does this fail?',
      '{"text":"b]"} why does this fail?',
    ],
    [
      "a text that starts with a quote",
      '"Cold" tulips: when do I plant them?',
      '"Cold" tulips: when do I plant them?',
    ],
  ])("leads the compact row with the request text: %s", (_, input, text) => {
    renderRow(input, "compact");
    expect(screen.getByRole("button").textContent).toBe(`${text}1.9s$0.25`);
  });

  it("cuts a long request text", () => {
    renderRow({ question: LONG_TEXT }, "compact");
    expect(screen.getByRole("button").textContent).toBe(
      `${LONG_TEXT.slice(0, 497)}...1.9s$0.25`,
    );
  });

  it.each([
    ["no input", undefined],
    ["an empty object", {}],
    ["a blank text", { question: "  " }],
    ["JSON without a message", { page: 2, filters: { status: "open" } }],
    ["JSON text without a message", '{"page":2,"filters":{"size":10}}'],
    ["JSON inside a field", { question: '{"page":2,"size":10}' }],
    ["a chat with only a system prompt", [SYSTEM_MESSAGE]],
    ["a list that is not a chat", [["tulips", "roses"], "daisies"]],
    ["a cut input with no complete text", cut({ context: LONG_TEXT })],
    ["a cut plain text", cut(`Tulips like "cold".\n${LONG_TEXT}`)],
    ["a cut list of numbers", cut(Array(5000).fill(123456))],
    [
      "a cut chat, where the first complete text is the system prompt",
      cut({
        messages: [SYSTEM_MESSAGE, { role: "user", content: LONG_TEXT }],
      }),
    ],
  ])("falls back to the trace id in the compact row: %s", (_, input) => {
    renderRow(input, "compact");
    expect(screen.getByRole("button").textContent).toBe(`${SHORT_ID}1.9s$0.25`);
  });

  it.each([
    ["no input", undefined],
    ["JSON without a message", { page: 2, filters: { status: "open" } }],
    ["a cut input", cut({ context: LONG_TEXT })],
  ])("shows the summary instead of the trace id: %s", (_, input) => {
    renderRow(input, "compact", { summary: SUMMARY });
    expect(screen.getByRole("button").textContent).toBe(`${SUMMARY}1.9s$0.25`);
  });

  it("keeps a readable request over the summary, also while summaries load", () => {
    renderRow({ question: QUESTION }, "compact", {
      summary: SUMMARY,
      isSummaryLoading: true,
    });
    expect(screen.getByRole("button").textContent).toBe(`${QUESTION}1.9s$0.25`);
  });

  it("shows no trace id while the summary loads", () => {
    renderRow(undefined, "compact", { isSummaryLoading: true });
    expect(screen.getByRole("button").textContent).toBe("1.9s$0.25");
  });

  it("keeps the trace id and every cell in the default row", () => {
    renderRow({ question: QUESTION }, "default", { summary: SUMMARY });
    const updatedAt = formatDate("2026-10-06T10:00:02Z");
    expect(screen.getByRole("button").textContent).toBe(
      `${SHORT_ID}1.9s6$0.25OpenAI${updatedAt}`,
    );
  });
});
