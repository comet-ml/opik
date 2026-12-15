import {
  billedListVersionOf,
  priceBilledGroup,
  priceBilledSpan,
  sharedCostVersionOf,
} from "./billedPrices";
import { CostedSpan, groupSpanCosts, parseCostVersion } from "./costBreakdown";
import type { ModelPriceResolution } from "./types";

const BUILT_IN = "1.1;ba80147cf";

const resolutionOf = (
  change: Partial<ModelPriceResolution> & { input: string; output: string },
): ModelPriceResolution => ({
  model: "gpt-4o-2024-08-06",
  provider: "openai",
  cost: "0",
  cost_source: "organization",
  list_version: 89,
  lines: [
    { name: "input", rate_per_million: change.input, source: "organization" },
    { name: "output", rate_per_million: change.output, source: "organization" },
  ],
  ...change,
});

// 25 input and 20 output tokens at the v89 override, 2.125 and 8.5 per 1M: the morning span of the 14 Dec QA.
const BILLED = resolutionOf({
  input: "2.125",
  output: "8.5",
  cost: "0.000223125",
  cost_version: "1.1;o89",
});

// The same span at v90's 2 and 8 per 1M.
const TODAY = resolutionOf({
  input: "2",
  output: "8",
  cost: "0.00021",
  list_version: 90,
  cost_version: "1.1;o90",
});

const spanOf = (change: Partial<CostedSpan> = {}): CostedSpan => ({
  model: "gpt-4o-2024-08-06",
  provider: "openai",
  usage: { prompt_tokens: 25, completion_tokens: 20, total_tokens: 45 },
  total_estimated_cost: 0.000223125,
  total_estimated_cost_version: "1.1;o89",
  ...change,
});

const builtIn = (
  change: Partial<ModelPriceResolution> & { input: string; output: string },
) =>
  resolutionOf({
    cost_source: "built_in",
    list_version: 0,
    ...change,
  });

const lineOf = (lines: { name: string }[], name: string) =>
  lines.find((line) => line.name === name);

describe("billedListVersionOf", () => {
  it("resolves a span against the list version it was stamped with", () => {
    expect(billedListVersionOf(parseCostVersion("1.1;o89"))).toBe(89);
  });

  it("resolves a built-in or fallback span with built-in prices only", () => {
    expect(billedListVersionOf(parseCostVersion(BUILT_IN))).toBe(0);
    expect(billedListVersionOf(parseCostVersion("1.1;fb"))).toBe(0);
  });

  it("has nothing to resolve for a cost the app sent or one never stamped", () => {
    expect(billedListVersionOf(parseCostVersion(""))).toBeUndefined();
    expect(billedListVersionOf(parseCostVersion("1.1"))).toBeUndefined();
  });
});

describe("priceBilledSpan", () => {
  it("shows the rates a span was billed at, and today's cost apart, once prices changed", () => {
    const { resolution, breakdown, check } = priceBilledSpan(
      spanOf(),
      TODAY,
      BILLED,
    );

    expect(check).toBe("billed");
    expect(resolution).toBe(BILLED);
    expect(lineOf(breakdown.lines, "input")).toMatchObject({
      tokens: 25,
      ratePerMillion: "2.125",
    });
    expect(lineOf(breakdown.lines, "output")).toMatchObject({
      tokens: 20,
      ratePerMillion: "8.5",
    });
    expect(breakdown.addsUp).toBe(true);
    expect(breakdown.today).toBe(0.00021);
    expect(breakdown.freshness).toEqual({
      status: "changed",
      fromVersions: [89],
    });
  });

  it("keeps today's rates when the history can't give back the span's list", () => {
    const { resolution, check } = priceBilledSpan(spanOf(), TODAY, {
      ...BILLED,
      cost_version: BUILT_IN,
    });

    expect(check).toBe("today");
    expect(resolution).toBe(TODAY);
  });

  it("shows today's built-in rates as billed while the built-in prices are the same files", () => {
    const span = spanOf({ total_estimated_cost_version: BUILT_IN });
    const billed = builtIn({
      input: "2.5",
      output: "10",
      cost: "0.0002625",
      cost_version: BUILT_IN,
    });

    const { resolution, breakdown, check } = priceBilledSpan(
      span,
      TODAY,
      billed,
    );

    expect(check).toBe("billed");
    expect(resolution).toBe(billed);
    expect(breakdown.addsUp).toBe(true);
    expect(breakdown.today).toBe(0.00021);
  });

  it("says built-in prices changed when other files no longer give the billed cost", () => {
    const span = spanOf({ total_estimated_cost_version: BUILT_IN });
    const billed = builtIn({
      input: "2.5",
      output: "10",
      cost: "0.0002625",
      cost_version: "1.1;b0000beef",
    });

    const { resolution, check } = priceBilledSpan(span, TODAY, billed);

    expect(check).toBe("built_in_changed");
    expect(resolution).toBe(TODAY);
  });

  it("counts other built-in files that still give the billed cost as billed", () => {
    const span = spanOf({
      total_estimated_cost_version: BUILT_IN,
      total_estimated_cost: 0.0002625,
    });
    const billed = builtIn({
      input: "2.5",
      output: "10",
      cost: "0.0002625",
      cost_version: "1.1;b0000beef",
    });

    expect(priceBilledSpan(span, TODAY, billed).check).toBe("billed");
  });

  it("checks a span priced while the organization's prices failed to load by its cost", () => {
    const span = spanOf({
      total_estimated_cost_version: "1.1;fb",
      total_estimated_cost: 0.0002625,
    });
    const billed = builtIn({
      input: "2.5",
      output: "10",
      cost: "0.0002625",
      cost_version: BUILT_IN,
    });

    expect(priceBilledSpan(span, TODAY, billed).check).toBe("billed");
    expect(
      priceBilledSpan({ ...span, total_estimated_cost: 0.0003 }, TODAY, billed)
        .check,
    ).toBe("built_in_changed");
  });

  it("explains an unstamped span with today's prices", () => {
    const { resolution, check } = priceBilledSpan(
      spanOf({ total_estimated_cost_version: "1.1" }),
      TODAY,
    );

    expect(check).toBe("today");
    expect(resolution).toBe(TODAY);
  });
});

describe("priceBilledGroup", () => {
  it("prices spans billed at one list version with its rates", () => {
    const { groups } = groupSpanCosts([spanOf(), spanOf()]);

    const { resolution, breakdown, check } = priceBilledGroup(
      groups[0],
      TODAY,
      BILLED,
    );

    expect(check).toBe("billed");
    expect(resolution).toBe(BILLED);
    expect(lineOf(breakdown.lines, "input")).toMatchObject({
      tokens: 50,
      ratePerMillion: "2.125",
    });
    expect(lineOf(breakdown.lines, "output")).toMatchObject({
      tokens: 40,
      ratePerMillion: "8.5",
    });
    expect(breakdown.unexplainedSpans).toBe(0);
    expect(breakdown.today).toBeCloseTo(0.00042, 12);
    expect(breakdown.changedSpans).toBe(2);
    expect(breakdown.fromVersions).toEqual([89, 89]);
  });

  it("keeps today's rates for spans billed at different versions", () => {
    const spans = [
      spanOf(),
      spanOf({ total_estimated_cost_version: "1.1;o90" }),
    ];
    const { groups } = groupSpanCosts(spans);

    expect(sharedCostVersionOf(spans)).toBeUndefined();
    expect(priceBilledGroup(groups[0], TODAY, BILLED)).toMatchObject({
      resolution: TODAY,
      check: "today",
    });
  });
});
