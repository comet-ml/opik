import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { ModelPriceResolution } from "@/lib/model-prices";
import {
  AUDIO_SPAN_COST,
  AUDIO_SPAN_USAGE,
  CUSTOM_RATES,
  audioSliceLines,
  searchLine,
  sliceLine,
  videoLine,
} from "@/lib/model-prices/customRates.fixture";
import { TooltipProvider } from "@/ui/tooltip";
import SpanCostBreakdown from "./SpanCostBreakdown";
import ThreadCostBreakdown from "./ThreadCostBreakdown";

const { resolve, resolveBatch, threadSpans } = vi.hoisted(() => ({
  resolve: vi.fn(),
  resolveBatch: vi.fn(),
  threadSpans: vi.fn(),
}));

vi.mock("@/api/model-prices/useModelPriceResolve", () => ({
  default: (request: unknown) => resolve(request),
}));

vi.mock("@/api/model-prices/useModelPriceResolveBatch", () => ({
  default: (requests: unknown, options: { enabled?: boolean }) =>
    options?.enabled
      ? resolveBatch(requests)
      : { data: undefined, isPending: true, isError: false },
}));

vi.mock("@/api/model-prices/useBuiltInPrices", () => ({
  default: () => ({
    data: [{ model: "gpt-4.1-mini", provider: "openai" }],
  }),
}));

vi.mock("./useThreadCostSpans", () => ({
  default: () => threadSpans(),
}));

const OVERRIDE: ModelPriceResolution = {
  model: "gpt-4.1-mini",
  provider: "openai",
  cost: "0.0000114",
  cost_source: "organization",
  list_version: 6,
  match: {
    provider: "openai",
    name_form: "exact",
    row: {
      model: "gpt-4.1-mini",
      provider: "openai",
      kind: "fixed",
      input_price: "0.12",
      output_price: "0.6",
    },
  },
  lines: [
    { name: "input", rate_per_million: "0.12", source: "organization" },
    { name: "output", rate_per_million: "0.6", source: "organization" },
    { name: "cache_read", rate_per_million: "0", source: "none" },
    { name: "cache_write", rate_per_million: "0", source: "none" },
  ],
};

const span = {
  id: "span-1",
  model: "gpt-4.1-mini",
  provider: "openai",
  usage: { prompt_tokens: 90, completion_tokens: 1, total_tokens: 91 },
  total_estimated_cost: 0.0000114,
  total_estimated_cost_version: "1.1;o6",
};

describe("SpanCostBreakdown", () => {
  beforeEach(() => {
    resolve.mockReset();
  });

  it("names the model an alias uses when its price type is hovered", async () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        match: {
          provider: "openai",
          name_form: "exact",
          row: {
            model: "gpt-4.1-mini",
            provider: "openai",
            kind: "alias",
            alias_of: { model: "gpt-4o", provider: "openai" },
          },
        },
      },
      isPending: false,
    });
    renderWithTooltips(<SpanCostBreakdown span={span} />);

    fireEvent.pointerMove(screen.getByText("Custom"), { pointerType: "mouse" });

    expect(
      await screen.findByRole("tooltip", {}, { timeout: 2000 }),
    ).toHaveTextContent("Uses gpt-4o's prices");
  });

  it("shows the prices the span ran with and exact amounts", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    render(<SpanCostBreakdown span={span} />);

    expect(screen.getByText("$0.0000114")).toBeTruthy();
    expect(screen.queryByText(/today's prices/)).toBeNull();
    expect(screen.getByText("Custom")).toBeTruthy();
    expect(screen.getByText("$0.0000108")).toBeTruthy();
    expect(screen.getByText("$0.0000006")).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();

    expect(screen.queryByText("Calculation details")).toBeNull();
    expect(resolve).toHaveBeenCalledWith({
      model: "gpt-4.1-mini",
      provider: "openai",
      usage: { prompt_tokens: 90, completion_tokens: 1, total_tokens: 91 },
    });
  });

  it("shows the requested model and the one the provider answered as", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          metadata: { reported_model: "gpt-4.1-mini-2025-04-14" },
        }}
      />,
    );

    expect(screen.getByText("gpt-4.1-mini")).toBeTruthy();
    expect(
      screen.getByText("Provider answered as gpt-4.1-mini-2025-04-14"),
    ).toBeTruthy();
    expect(resolve).toHaveBeenCalledWith(
      expect.objectContaining({ model: "gpt-4.1-mini" }),
    );
  });

  it.each([
    ["no metadata", undefined],
    ["no reported model", { created_from: "playground" }],
    ["the requested model", { reported_model: "gpt-4.1-mini" }],
    ["a blank reported model", { reported_model: "  " }],
    ["a reported model that isn't text", { reported_model: 5 }],
  ])("shows one model for a span with %s", (_, metadata) => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    render(<SpanCostBreakdown span={{ ...span, metadata }} />);

    expect(screen.getByText("gpt-4.1-mini")).toBeTruthy();
    expect(screen.queryByText(/Provider answered as/)).toBeNull();
  });

  it("holds a cached answer back while it is being checked again", () => {
    resolve.mockReturnValue({
      data: OVERRIDE,
      isPending: false,
      isRevalidating: true,
    });
    render(<SpanCostBreakdown span={span} />);

    expect(screen.queryByText("Custom")).toBeNull();
    expect(screen.queryByText("Rate/1M tok")).toBeNull();
  });

  it("shows a rate with enough decimals to check the cost by hand", () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        model: "claude-sonnet-4-5",
        provider: "anthropic",
        cost: "0.000675",
        lines: [
          { name: "input", rate_per_million: "3", source: "built_in" },
          { name: "output", rate_per_million: "15", source: "built_in" },
          { name: "cache_read", rate_per_million: "0.3", source: "built_in" },
          {
            name: "cache_write",
            rate_per_million: "3.375",
            source: "organization",
          },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          model: "claude-sonnet-4-5",
          provider: "anthropic",
          usage: {
            input_tokens: 0,
            output_tokens: 0,
            cache_creation_input_tokens: 200,
          },
          total_estimated_cost: 0.000675,
        }}
      />,
    );

    expect(screen.getByText("$3.375")).toBeTruthy();
  });

  it("bills a free row's cached tokens at $0, not at the input rate", () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        cost: "0.0000006",
        match: {
          ...OVERRIDE.match,
          row: { ...OVERRIDE.match!.row!, input_price: "0" },
        },
        lines: [
          { name: "input", rate_per_million: "0", source: "organization" },
          { name: "output", rate_per_million: "0.6", source: "organization" },
          { name: "cache_read", rate_per_million: "0", source: "none" },
          { name: "cache_write", rate_per_million: "0", source: "none" },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: {
            prompt_tokens: 1000,
            completion_tokens: 1,
            "prompt_tokens_details.cached_tokens": 400,
          },
          total_estimated_cost: 0.0000006,
        }}
      />,
    );

    expect(screen.getByText("400")).toBeTruthy();
    expect(screen.queryByText("*")).toBeNull();
    expect(screen.queryByText(/No cache price/)).toBeNull();
  });

  it("shows a rate with more than 4 decimals rounded to 4", () => {
    resolve.mockReturnValue({
      data: {
        ...OVERRIDE,
        cost: "0.000640586",
        match: { provider: "openrouter", name_form: "exact" },
        lines: [
          { name: "input", rate_per_million: "0.640586", source: "built_in" },
          { name: "output", rate_per_million: "1.5039", source: "built_in" },
          { name: "cache_read", rate_per_million: "0.21", source: "built_in" },
          { name: "cache_write", rate_per_million: "0", source: "none" },
        ],
      },
      isPending: false,
    });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: { prompt_tokens: 1000, completion_tokens: 0 },
          total_estimated_cost: 0.000640586,
        }}
      />,
    );

    expect(screen.getByText("$0.6406")).toBeTruthy();
  });

  it("says when prices changed since the span ran", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    render(
      <SpanCostBreakdown
        span={{
          ...span,
          total_estimated_cost: 0.00002,
          total_estimated_cost_version: "1.1;o4",
        }}
      />,
    );

    expect(
      screen.getByText(
        "These are today's prices. This span ran at different ones.",
      ),
    ).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since this span ran (price list v4 → v6). The rates below are today's: this span would cost $0.0000114 now.",
      ),
    ).toBeTruthy();
  });

  it("flags lines that don't add up to the backend's cost", () => {
    resolve.mockReturnValue({
      data: { ...OVERRIDE, cost: "0.00002" },
      isPending: false,
    });
    render(
      <SpanCostBreakdown span={{ ...span, total_estimated_cost: 0.00002 }} />,
    );

    expect(screen.getByText(/may not add up exactly/)).toBeTruthy();
  });

  it("doesn't explain a cost the app sent", () => {
    resolve.mockReturnValue({ isPending: true });
    render(
      <SpanCostBreakdown
        span={{ ...span, total_estimated_cost_version: undefined }}
      />,
    );

    expect(
      screen.getByText("Cost sent by your app; Opik didn't estimate it."),
    ).toBeTruthy();
    expect(screen.queryByText("Rate/1M tok")).toBeNull();
  });
});

const renderThread = (cost: number) =>
  render(<ThreadCostBreakdown projectId="p" threadId="t" cost={cost} />, {
    wrapper: TooltipProvider,
  });

const threadOf = (spans: object[]) =>
  threadSpans.mockReturnValue({
    spans,
    isPending: false,
    isError: false,
    isTruncated: false,
    tracesShown: 1,
    tracesTotal: 1,
  });

const changedSpan = {
  ...span,
  total_estimated_cost: 0.00002,
  total_estimated_cost_version: "1.1;o4",
};

describe("ThreadCostBreakdown", () => {
  it("speaks of one span as this span and it", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([changedSpan]);

    renderThread(0.00002);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(
      screen.getByText(
        "These are today's prices. This span ran at different ones.",
      ),
    ).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since this span ran (price list v4 → v6). The rates below are today's: this span would cost $0.0000114 now.",
      ),
    ).toBeTruthy();
  });

  it("says nothing about the prices of a model whose one span ran at today's", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([span]);

    renderThread(0.0000114);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.getByText("$0.0000108")).toBeTruthy();
    expect(screen.queryByText(/ran at|today's prices/)).toBeNull();
  });

  it("counts the changed spans of a model with several", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([
      span,
      { ...span, id: "span-2" },
      { ...changedSpan, id: "span-3" },
    ]);

    renderThread(0.0000428);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(
      screen.getByText(
        "These are today's prices. These spans ran at different ones.",
      ),
    ).toBeTruthy();
    expect(
      screen.getByText(
        "Prices changed since 1 of these 3 spans ran (price list v4 → v6). The rates below are today's: these spans would cost $0.0000342 now.",
      ),
    ).toBeTruthy();
  });

  it("shows a long model name in full on hover", async () => {
    const model = "accounts/acme/models/llama-v3p1-405b-instruct-long-name";
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([{ ...span, model, provider: "fireworks_ai" }]);

    renderThread(0.0000114);
    fireEvent.pointerMove(screen.getByText(model), { pointerType: "mouse" });

    expect(
      await screen.findByRole("tooltip", {}, { timeout: 2000 }),
    ).toHaveTextContent(`${model} · fireworks_ai`);
  });

  it("says the cost came from the app when no span was estimated", () => {
    threadOf([
      {
        ...span,
        total_estimated_cost: 0.002,
        total_estimated_cost_version: "",
      },
    ]);

    renderThread(0.002);

    expect(screen.getByText("1 span with a cost")).toBeTruthy();
    expect(
      screen.getByText("Cost sent by your app; Opik didn't estimate it."),
    ).toBeTruthy();
    expect(screen.queryByText("Model")).toBeNull();
    expect(screen.queryByText(/0 models/)).toBeNull();
  });

  it("groups the thread's spans by model and says when traces were left out", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadSpans.mockReturnValue({
      spans: [
        span,
        { ...span, id: "span-2" },
        {
          ...span,
          id: "span-3",
          model: "claude-haiku-4-5",
          provider: "anthropic",
          usage: { input_tokens: 10, output_tokens: 5 },
          total_estimated_cost: 0.00003,
        },
        {
          ...span,
          id: "span-4",
          total_estimated_cost: 0.001,
          total_estimated_cost_version: "",
        },
      ],
      isPending: false,
      isError: false,
      isTruncated: false,
      tracesShown: 20,
      tracesTotal: 57,
    });

    renderThread(0.0021);

    expect(screen.getByText("4 spans with a cost · 2 models")).toBeTruthy();
    expect(screen.getByText("claude-haiku-4-5")).toBeTruthy();
    expect(screen.getByText("Sent by your app")).toBeTruthy();
    expect(
      screen.getByText("Based on the first 20 of 57 traces with a cost."),
    ).toBeTruthy();

    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.queryByText(/ran at|today's prices/)).toBeNull();
    expect(screen.getByText("$0.0000216")).toBeTruthy();
  });
});

const renderWithTooltips = (ui: React.ReactElement) =>
  render(ui, { wrapper: TooltipProvider });

const customRated = (searches: number): ModelPriceResolution => ({
  ...OVERRIDE,
  // 90 input tokens × $0.12 + 1 output × $0.6 per 1M, plus 2 video seconds × $0.1 and searches × $10 per 1K.
  cost: String(0.0000108 + 0.0000006 + 0.2 + (searches * 10) / 1000),
  match: {
    provider: "openai",
    name_form: "exact",
    row: {
      ...OVERRIDE.match!.row!,
      custom_rates: CUSTOM_RATES,
    },
  },
  unit_lines: [videoLine(2), searchLine(searches)],
});

describe("custom rates in the cost breakdown", () => {
  beforeEach(() => {
    resolve.mockReset();
    resolveBatch.mockReset();
  });

  it("shows what each custom rate added to a span on top of its tokens", () => {
    const priced = customRated(3);
    resolve.mockReturnValue({ data: priced, isPending: false });
    renderWithTooltips(
      <SpanCostBreakdown
        span={{ ...span, total_estimated_cost: Number(priced.cost) }}
      />,
    );

    expect(screen.getByText("90")).toBeTruthy();
    expect(screen.getByText("$0.0000108")).toBeTruthy();
    expect(screen.getByText("Custom rates").parentElement).toHaveClass(
      "border-t",
    );
    expect(screen.getByText("Web searches")).toBeTruthy();
    expect(screen.getByText("3 requests")).toBeTruthy();
    expect(screen.getByText("$10 / 1K requests")).toBeTruthy();
    expect(screen.getByText("$0.03")).toBeTruthy();
    expect(screen.getByText("Video seconds")).toBeTruthy();
    expect(screen.getByText("2 seconds")).toBeTruthy();
    expect(screen.getByText("$0.1 / second")).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });

  it("wraps a long custom rate label instead of cutting it, keeping the cost on one line", () => {
    const label =
      "Seconds of long-form audio the provider transcribed and diarized, billed apart from the tokens";
    resolve.mockReturnValue({
      data: {
        ...customRated(3),
        unit_lines: [videoLine(2), { ...searchLine(3), label }],
      },
      isPending: false,
    });
    renderWithTooltips(
      <SpanCostBreakdown
        span={{ ...span, total_estimated_cost: Number(customRated(3).cost) }}
      />,
    );

    const shown = screen.getByText(label);
    expect(shown).not.toHaveClass("truncate");
    expect(shown).toHaveClass("whitespace-normal", "break-words");
    expect(shown.parentElement).toHaveClass(
      "grid-cols-[minmax(6rem,1fr)_auto_auto_auto]",
    );
    expect(screen.getByText("$0.03")).toHaveClass("whitespace-nowrap");
    expect(screen.getByText("Video seconds")).not.toHaveClass("truncate");
  });

  it("keeps a short label readable when a long amount and rate would squeeze it, wrapping them instead", () => {
    // 1,136 ms of GPU time at $0.0006 per 1K ms: amount and rate are wider than the card on one line.
    const gpuTime = {
      field_key: "gpu_ms",
      label: "GPU time",
      unit: "millisecond",
      rate: "0.0006",
      rate_per: 1000,
      amount: 1136,
      cost: "0.0006816",
    };
    resolve.mockReturnValue({
      data: { ...customRated(0), unit_lines: [gpuTime] },
      isPending: false,
    });
    renderWithTooltips(
      <SpanCostBreakdown
        span={{ ...span, total_estimated_cost: Number(customRated(0).cost) }}
      />,
    );

    const label = screen.getByText("GPU time");
    expect(label.parentElement).toHaveClass(
      "grid-cols-[minmax(6rem,1fr)_auto_auto_auto]",
    );
    expect(label.parentElement).not.toHaveClass("whitespace-nowrap");
    expect(screen.getByText("1,136 milliseconds")).not.toHaveClass(
      "whitespace-nowrap",
    );
    expect(screen.getByText("$0.0006816")).toHaveClass("whitespace-nowrap");
  });

  it("keeps audio tokens in the token lines and adds a custom rate on top", () => {
    // Token lines: 700 input × $2 + 200 cache read × $0.5 + 100 cache write × $2.5 + 50 output × $8 per 1M. The
    // backend bills the 100 audio tokens inside the input at a built-in audio rate of $40 per 1M, so its token cost
    // is 100 × $38 per 1M more than the lines, as on a span without custom rates. The custom rate adds 3 searches.
    const tokenCost = 0.0014 + 0.0001 + 0.00025 + 0.0004 + 0.0038;
    const cost = tokenCost + 0.03;
    resolve.mockReturnValue({
      data: {
        ...customRated(3),
        cost: String(cost),
        lines: [
          { name: "input", rate_per_million: "2", source: "organization" },
          { name: "output", rate_per_million: "8", source: "organization" },
          {
            name: "cache_read",
            rate_per_million: "0.5",
            source: "organization",
          },
          {
            name: "cache_write",
            rate_per_million: "2.5",
            source: "organization",
          },
        ],
        unit_lines: [searchLine(3)],
      },
      isPending: false,
    });
    renderWithTooltips(
      <SpanCostBreakdown
        span={{
          ...span,
          usage: {
            prompt_tokens: 1000,
            completion_tokens: 50,
            total_tokens: 1050,
            "prompt_tokens_details.cached_tokens": 200,
            "prompt_tokens_details.cache_write_tokens": 100,
            "prompt_tokens_details.audio_tokens": 100,
          },
          total_estimated_cost: cost,
        }}
      />,
    );

    expect(screen.getByText("$0.03595")).toBeTruthy();
    ["Input", "Cache read", "Cache write", "Output"].forEach((label) =>
      expect(screen.getByText(label)).toBeTruthy(),
    );
    expect(screen.getByText("700")).toBeTruthy();
    expect(screen.getByText("$0.0014")).toBeTruthy();
    expect(screen.getByText("Web searches")).toBeTruthy();
    expect(screen.getByText("$0.03")).toBeTruthy();
    expect(
      screen.getByText(
        "The breakdown may not add up exactly: this model may bill audio tokens at rates not shown here.",
      ),
    ).toBeTruthy();
  });

  it("shows the seconds a video model's custom rate bills, and adds up", () => {
    const sora: ModelPriceResolution = {
      model: "sora-2",
      provider: "openai",
      cost: "0.8",
      cost_source: "organization",
      list_version: 6,
      match: {
        provider: "openai",
        name_form: "exact",
        row: {
          model: "sora-2",
          provider: "openai",
          kind: "fixed",
          custom_rates: [CUSTOM_RATES[0]],
        },
        type: "override",
      },
      lines: [
        { name: "input", rate_per_million: "0", source: "none" },
        { name: "output", rate_per_million: "0", source: "none" },
        { name: "cache_read", rate_per_million: "0", source: "none" },
        { name: "cache_write", rate_per_million: "0", source: "none" },
      ],
      unit_lines: [videoLine(8)],
    };
    resolve.mockReturnValue({ data: sora, isPending: false });
    renderWithTooltips(
      <SpanCostBreakdown
        span={{
          ...span,
          model: "sora-2",
          usage: { video_duration_seconds: 8 },
          total_estimated_cost: 0.8,
        }}
      />,
    );

    expect(screen.getByText("Custom")).toBeTruthy();
    expect(screen.getByText("Video seconds")).toBeTruthy();
    expect(screen.getByText("8 seconds")).toBeTruthy();
    expect(screen.getByText("$0.1 / second")).toBeTruthy();
    expect(screen.queryByText("Rate/1M tok")).toBeNull();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });

  it("says no price applies when the model has none", () => {
    resolve.mockReturnValue({
      data: { ...OVERRIDE, cost: "0", cost_source: "none", match: null },
      isPending: false,
    });
    renderWithTooltips(
      <SpanCostBreakdown span={{ ...span, total_estimated_cost: 0 }} />,
    );

    expect(
      screen.getByText("No price applies to this model today."),
    ).toBeTruthy();
    expect(screen.queryByText("Rate/1M tok")).toBeNull();
  });

  it("shows a model priced only by custom rates without empty token lines", () => {
    resolve.mockReturnValue({
      data: {
        ...customRated(3),
        cost: "0.03",
        lines: [],
        unit_lines: [searchLine(3)],
      },
      isPending: false,
    });
    renderWithTooltips(
      <SpanCostBreakdown
        span={{ ...span, usage: {}, total_estimated_cost: 0.03 }}
      />,
    );

    expect(screen.getByText("Custom rates").parentElement).not.toHaveClass(
      "border-t",
    );
    expect(screen.getByText("3 requests")).toBeTruthy();
    expect(screen.queryByText("Rate/1M tok")).toBeNull();
    expect(
      screen.queryByText("No price applies to this model today."),
    ).toBeNull();
  });

  it("prices a group's spans one by one when the row has custom rates", () => {
    resolve.mockReturnValue({ data: customRated(3), isPending: false });
    resolveBatch.mockReturnValue({
      data: [customRated(3), customRated(5)],
      isPending: false,
      isError: false,
    });
    threadOf([
      { ...span, total_estimated_cost: Number(customRated(3).cost) },
      {
        ...span,
        id: "span-2",
        total_estimated_cost: Number(customRated(5).cost),
      },
    ]);

    renderThread(Number(customRated(3).cost) + Number(customRated(5).cost));
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(resolveBatch).toHaveBeenCalledTimes(2);
    const [todayRequests, billedRequests] = resolveBatch.mock.calls.map(
      ([requests]) => requests,
    );
    expect(todayRequests).toHaveLength(2);
    expect(todayRequests[0].list_version).toBeUndefined();
    expect(billedRequests).toMatchObject([
      { list_version: 6 },
      { list_version: 6 },
    ]);
    expect(screen.getByText("8 requests")).toBeTruthy();
    expect(screen.getByText("4 seconds")).toBeTruthy();
    expect(screen.queryByText(/Prices changed|today's prices/)).toBeNull();
  });

  it("shows the custom rates the spans were billed with when today's differ", () => {
    const pricedAt = (rate: number, searches: number, version: number) => ({
      ...customRated(searches),
      cost: String(0.0000108 + 0.0000006 + 0.2 + (searches * rate) / 1000),
      list_version: version,
      cost_version: `1.1;o${version}`,
      unit_lines: [
        videoLine(2),
        {
          ...searchLine(searches),
          rate: String(rate),
          cost: String((searches * rate) / 1000),
        },
      ],
    });
    const priceOf = (
      request: { list_version?: number },
      searches: number,
    ): ModelPriceResolution =>
      request.list_version === 6
        ? pricedAt(10, searches, 6)
        : pricedAt(20, searches, 7);
    resolve.mockImplementation((request) => ({
      data: priceOf(request, 3),
      isPending: false,
    }));
    resolveBatch.mockImplementation(
      (requests: { list_version?: number }[]) => ({
        data: requests.map((request, index) =>
          priceOf(request, index === 0 ? 3 : 5),
        ),
        isPending: false,
        isError: false,
      }),
    );
    threadOf([
      { ...span, total_estimated_cost: Number(customRated(3).cost) },
      {
        ...span,
        id: "span-2",
        total_estimated_cost: Number(customRated(5).cost),
      },
    ]);

    renderThread(Number(customRated(3).cost) + Number(customRated(5).cost));
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.getByText("Custom rates")).toBeTruthy();
    expect(screen.getByText("8 requests")).toBeTruthy();
    expect(screen.getByText("$10 / 1K requests")).toBeTruthy();
    expect(screen.queryByText("$20 / 1K requests")).toBeNull();
    expect(screen.getByText("These spans ran at these prices.")).toBeTruthy();
  });

  it("explains a group with today's prices when the billed span prices fail to load", () => {
    resolve.mockReturnValue({
      data: { ...customRated(3), cost_version: "1.1;o6" },
      isPending: false,
    });
    resolveBatch.mockImplementation((requests: { list_version?: number }[]) =>
      requests[0].list_version === 6
        ? { data: undefined, isPending: false, isError: true }
        : { data: [customRated(3)], isPending: false, isError: false },
    );
    threadOf([{ ...span, total_estimated_cost: Number(customRated(3).cost) }]);

    renderThread(Number(customRated(3).cost));
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(screen.queryByText(/Couldn't load/)).toBeNull();
    expect(screen.getByText("Custom rates")).toBeTruthy();
    expect(screen.getByText("3 requests")).toBeTruthy();
  });

  it("says the prices couldn't load, not that they changed, when today's span prices fail to load", () => {
    resolve.mockReturnValue({ data: customRated(3), isPending: false });
    resolveBatch.mockImplementation((requests: { list_version?: number }[]) =>
      requests[0].list_version === undefined
        ? { data: undefined, isPending: false, isError: true }
        : { data: [customRated(3)], isPending: false, isError: false },
    );
    threadOf([
      {
        ...span,
        total_estimated_cost: Number(customRated(3).cost),
        total_estimated_cost_version: "1.1;o1",
      },
    ]);

    renderThread(Number(customRated(3).cost));
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(
      screen.getByText("Couldn't load the prices for this model."),
    ).toBeTruthy();
    expect(screen.queryByText(/Prices changed/)).toBeNull();
    expect(screen.queryByText(/today's prices/)).toBeNull();
    expect(screen.queryByText("Input")).toBeNull();
  });

  it("doesn't price spans one by one for a row without custom rates", () => {
    resolve.mockReturnValue({ data: OVERRIDE, isPending: false });
    threadOf([span]);

    renderThread(0.0000114);
    fireEvent.click(screen.getByText("gpt-4.1-mini"));

    expect(resolveBatch).not.toHaveBeenCalled();
    expect(screen.queryByText("Custom rates")).toBeNull();
  });

  it("prices spans one by one when the row rates token slices, and takes their tokens out of the token lines", () => {
    resolve.mockReturnValue({ data: audioPriced(), isPending: false });
    resolveBatch.mockImplementation((requests: unknown[]) => ({
      data: requests.map(() => audioPriced()),
      isPending: false,
      isError: false,
    }));
    threadOf([audioSpan, { ...audioSpan, id: "span-2" }]);

    renderThread(2 * AUDIO_SPAN_COST);
    fireEvent.click(screen.getByText("crqa-audio"));

    expect(resolveBatch).toHaveBeenCalled();
    expect(screen.getByText("3,000")).toBeTruthy();
    expect(screen.getByText("Audio input tokens")).toBeTruthy();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });
});

const AUDIO_ROW = {
  model: "crqa-audio",
  provider: "openai",
  kind: "fixed" as const,
  input_price: "2.5",
  output_price: "10",
  custom_rates: [
    { field_key: "audio_input_tokens", rate: "40" },
    { field_key: "audio_output_tokens", rate: "80" },
    { field_key: "reasoning_tokens", rate: "30" },
  ],
};

const audioPriced = (
  unitLines: ModelPriceResolution["unit_lines"] = audioSliceLines(),
): ModelPriceResolution => ({
  model: "crqa-audio",
  provider: "openai",
  cost: String(AUDIO_SPAN_COST),
  cost_source: "organization",
  list_version: 6,
  match: { provider: "openai", name_form: "exact", row: AUDIO_ROW },
  lines: [
    { name: "input", rate_per_million: "2.5", source: "organization" },
    { name: "output", rate_per_million: "10", source: "organization" },
    { name: "cache_read", rate_per_million: "0", source: "none" },
    { name: "cache_write", rate_per_million: "0", source: "none" },
  ],
  unit_lines: unitLines,
});

const audioSpan = {
  id: "span-1",
  model: "crqa-audio",
  provider: "openai",
  usage: AUDIO_SPAN_USAGE,
  total_estimated_cost: AUDIO_SPAN_COST,
  total_estimated_cost_version: "1.1;o6",
};

describe("the organization's own audio and reasoning rates on the card", () => {
  beforeEach(() => {
    resolve.mockReset();
  });

  const shownRows = () => {
    const header = screen.getByText("Rate/1M tok");
    const cells = Array.from(header.parentElement!.children).map(
      (cell) => cell.textContent,
    );
    const rows: (string | null)[][] = [];
    for (let i = 4; i < cells.length; i += 4) rows.push(cells.slice(i, i + 4));
    return rows;
  };

  it("shows each slice under the line it bills apart from, and the lines add up", () => {
    resolve.mockReturnValue({ data: audioPriced(), isPending: false });
    renderWithTooltips(<SpanCostBreakdown span={audioSpan} />);

    expect(shownRows()).toEqual([
      ["Input", "1,500", "$2.50", "$0.00375"],
      ["Audio input tokens", "500", "$40", "$0.02"],
      ["Output", "500", "$10.00", "$0.005"],
      ["Audio output tokens", "200", "$80", "$0.016"],
      ["Reasoning tokens", "300", "$30", "$0.009"],
    ]);
    expect(screen.queryByText("Custom rates")).toBeNull();
    expect(screen.queryByText(/may not add up/)).toBeNull();
  });

  it("shows a slice's rate as the row saved it, so its cost can be checked by hand", () => {
    resolve.mockReturnValue({
      data: audioPriced([
        sliceLine("audio_input_tokens", "Audio input tokens", 1.23456, 500),
      ]),
      isPending: false,
    });
    renderWithTooltips(<SpanCostBreakdown span={audioSpan} />);

    expect(shownRows()).toContainEqual([
      "Audio input tokens",
      "500",
      "$1.23456",
      "$0.00061728",
    ]);
  });

  it("keeps today's lines and note when the backend sends no slice lines", () => {
    resolve.mockReturnValue({ data: audioPriced(null), isPending: false });
    renderWithTooltips(<SpanCostBreakdown span={audioSpan} />);

    expect(shownRows()).toEqual([
      ["Input", "2,000", "$2.50", "$0.005"],
      ["Output", "1,000", "$10.00", "$0.01"],
    ]);
    expect(
      screen.getByText(
        "The breakdown may not add up exactly: this model may bill audio tokens or reasoning tokens at rates not shown here.",
      ),
    ).toBeTruthy();
  });
});
