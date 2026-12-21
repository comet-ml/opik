import { describe, expect, it } from "vitest";
import { SPAN_TYPE } from "@/types/traces";
import {
  isUnpricedLlmSpan,
  noPriceSpansOf,
  rowProvidersReason,
  unpricedModelLabel,
  unpricedModelsOf,
  unpricedReason,
  unpricedSpansLabel,
  unpricedSpansOf,
} from "./unpriced";

const llmSpan = {
  type: SPAN_TYPE.llm,
  model: "stg-test-unknown-xyz",
  provider: "acme",
  usage: { prompt_tokens: 1000, completion_tokens: 500, total_tokens: 1500 },
  total_estimated_cost: undefined as number | undefined,
};

describe("isUnpricedLlmSpan", () => {
  it("flags an LLM span with a model and tokens but no cost", () => {
    expect(isUnpricedLlmSpan(llmSpan)).toBe(true);
  });

  it("flags a span whose usage only has a provider's own keys", () => {
    expect(
      isUnpricedLlmSpan({
        ...llmSpan,
        usage: { prompt_token_count: 8, candidates_token_count: 1 } as never,
      }),
    ).toBe(true);
  });

  it.each([
    ["a cost of 0 (a free row)", { total_estimated_cost: 0 }],
    ["a cost", { total_estimated_cost: 0.0005 }],
    ["a non-LLM span", { type: SPAN_TYPE.tool }],
    ["no model", { model: " " }],
    [
      "no tokens",
      { usage: { prompt_tokens: 0, completion_tokens: 0, total_tokens: 0 } },
    ],
    ["no usage", { usage: undefined }],
  ])("leaves out %s", (_, change) => {
    expect(isUnpricedLlmSpan({ ...llmSpan, ...change })).toBe(false);
  });

  it("keeps only unpriced LLM spans of a list", () => {
    const priced = { ...llmSpan, total_estimated_cost: 0.001 };
    const free = { ...llmSpan, total_estimated_cost: 0 };
    expect(unpricedSpansOf([priced, llmSpan, free])).toEqual([llmSpan]);
    expect(unpricedSpansOf(undefined)).toEqual([]);
  });
});

describe("noPriceSpansOf", () => {
  const priced = { ...llmSpan, model: "gpt-4o-mini", total_estimated_cost: 1 };
  const otherUnpriced = { ...llmSpan, model: "other-unknown-model" };
  const tool = { ...llmSpan, type: SPAN_TYPE.tool };

  it("checks only the span itself when a span is shown", () => {
    expect(
      noPriceSpansOf({ span: llmSpan, traceSpans: [otherUnpriced, priced] }),
    ).toEqual([llmSpan]);
  });

  it("shows nothing for a span that is not an unpriced LLM call, even when its trace has some", () => {
    expect(noPriceSpansOf({ span: tool, traceSpans: [llmSpan] })).toEqual([]);
  });

  it("shows nothing for a priced span, even when its trace has unpriced spans", () => {
    expect(
      noPriceSpansOf({
        cost: priced.total_estimated_cost,
        span: priced,
        traceSpans: [llmSpan],
      }),
    ).toEqual([]);
  });

  it("lists a trace's unpriced LLM spans when the trace has no cost", () => {
    expect(
      noPriceSpansOf({ traceSpans: [priced, llmSpan, tool, otherUnpriced] }),
    ).toEqual([llmSpan, otherUnpriced]);
  });

  it.each([
    ["has a cost", 0.002],
    ["is free", 0],
  ])("shows nothing for a trace that %s", (_, cost) => {
    expect(noPriceSpansOf({ cost, traceSpans: [priced, llmSpan] })).toEqual([]);
  });

  it("shows nothing for a trace whose spans haven't loaded", () => {
    expect(noPriceSpansOf({})).toEqual([]);
  });
});

describe("unpricedReason", () => {
  it("names the model and the provider", () => {
    expect(unpricedReason(llmSpan)).toBe(
      "Opik has no price for stg-test-unknown-xyz on acme, so this span's cost isn't counted.",
    );
  });

  it("says a span without a provider can't get a built-in price", () => {
    expect(unpricedReason({ model: "gpt-4o-mini", provider: undefined })).toBe(
      "This span has no provider, so Opik can't look up a built-in price for gpt-4o-mini.",
    );
  });
});

describe("unpricedModelsOf, unpricedModelLabel and unpricedSpansLabel", () => {
  it("lists each model and provider once", () => {
    expect(
      unpricedModelsOf([llmSpan, llmSpan, { ...llmSpan, provider: undefined }]),
    ).toEqual([
      { model: "stg-test-unknown-xyz", provider: "acme" },
      { model: "stg-test-unknown-xyz", provider: "" },
    ]);
  });

  it("names a listed model's provider, or says why having none matters", () => {
    expect(unpricedModelLabel({ model: "acme-llm", provider: "acme" })).toBe(
      "acme-llm (acme)",
    );
    expect(unpricedModelLabel({ model: "gpt-4o-mini", provider: "" })).toBe(
      "gpt-4o-mini (no provider, so Opik can't look up a built-in price)",
    );
  });

  it("names every provider the organization's rows for a model are on", () => {
    expect(
      rowProvidersReason("gpt-4o-mini", ["azure", "openai", "vertex_ai"]),
    ).toBe(
      "Your organization's gpt-4o-mini rows are for azure, openai and vertex_ai, but only an Any provider row prices spans with no provider.",
    );
  });

  it("counts spans in words", () => {
    expect(unpricedSpansLabel(1)).toBe("1 LLM span has no price");
    expect(unpricedSpansLabel(3)).toBe("3 LLM spans have no price");
  });
});
