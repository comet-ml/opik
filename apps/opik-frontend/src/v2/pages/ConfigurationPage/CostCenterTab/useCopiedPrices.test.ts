import { useState } from "react";
import { describe, expect, it } from "vitest";
import { act, renderHook } from "@testing-library/react";
import {
  CopySource,
  CopySourceOf,
  ModelPriceRow,
  PriceField,
  identityOf,
} from "@/lib/model-prices";
import { RateLine } from "./RatePriceLine";
import { Line } from "./priceLines";
import useCopiedPrices, { openingCopyOf } from "./useCopiedPrices";

const OPENAI: CopySource = {
  from: "gpt-4o|openai",
  prices: { input_price: "2.5", output_price: "10" },
  rates: [{ field_key: "web_search_requests", rate: "10" }],
};
const AZURE: CopySource = {
  from: "gpt-4o|azure",
  prices: { input_price: "3", output_price: "12" },
  rates: [],
};

type Props = {
  target: { model: string; provider: string };
  ownProvider: string;
  sources: CopySource[];
  kind?: ModelPriceRow["kind"];
};

const lookupOf =
  (sources: CopySource[]): CopySourceOf =>
  (target, provider) =>
    sources.find(
      (source) =>
        source.from ===
        identityOf({
          model: target.model,
          provider: target.provider || provider,
        }),
    );

const renderCopy = (initialProps: Props) => {
  let id = 0;
  return renderHook(
    ({ target, ownProvider, sources, kind = "alias" }: Props) => {
      const [lines, setLines] = useState<Line[]>([]);
      const [rateLines, setRateLines] = useState<RateLine[]>([]);
      const copy = useCopiedPrices({
        opening: openingCopyOf(undefined, lookupOf(sources)),
        kind,
        target,
        ownProvider,
        copySourceOf: lookupOf(sources),
        lines,
        setLines,
        rateLines,
        setRateLines,
        newId: () => (id += 1),
        rateKeyOf: (fieldKey) => fieldKey.toLowerCase(),
      });
      return { ...copy, lines, rateLines, setLines };
    },
    { initialProps },
  );
};

const GPT_4O_ON_OPENAI: Props = {
  target: { model: "gpt-4o", provider: "openai" },
  ownProvider: "",
  sources: [OPENAI, AZURE],
};

const priceOf = (lines: Line[], field: PriceField) =>
  lines.find((line) => line.field === field)?.value;

const typeOver = (
  result: {
    current: { setLines: (update: (lines: Line[]) => Line[]) => void };
  },
  field: PriceField,
  value: string,
) =>
  act(() =>
    result.current.setLines((lines) =>
      lines.map((line) => (line.field === field ? { ...line, value } : line)),
    ),
  );

describe("useCopiedPrices", () => {
  it("copies the target's prices and rates, and saves an alias while they are left as they are", () => {
    const { result } = renderCopy(GPT_4O_ON_OPENAI);

    expect(priceOf(result.current.lines, "input_price")).toBe("2.5");
    expect(priceOf(result.current.lines, "output_price")).toBe("10");
    expect(result.current.rateLines.map((line) => line.rate)).toEqual(["10"]);
    expect(result.current.isCopyShown).toBe(true);
    expect(result.current.rowKind).toBe("alias");
  });

  it("saves the prices as the model's own once one is typed over", () => {
    const { result } = renderCopy(GPT_4O_ON_OPENAI);

    typeOver(result, "output_price", "12");

    expect(result.current.rowKind).toBe("fixed");
  });

  it("keeps a price typed over the copy while the model's own provider is typed", () => {
    const { result, rerender } = renderCopy(GPT_4O_ON_OPENAI);
    typeOver(result, "output_price", "12");

    rerender({ ...GPT_4O_ON_OPENAI, ownProvider: "acme" });

    expect(priceOf(result.current.lines, "output_price")).toBe("12");
    expect(result.current.isCopyShown).toBe(true);
  });

  it("hides the copy while its target finds no row, and shows it with the prices typed over when the row is found again", () => {
    const { result, rerender } = renderCopy(GPT_4O_ON_OPENAI);
    typeOver(result, "output_price", "12");

    rerender({
      ...GPT_4O_ON_OPENAI,
      target: { model: "gpt-4o", provider: "opena" },
    });
    expect(result.current.isCopyShown).toBe(false);
    expect(result.current.rowKind).toBe("alias");

    rerender(GPT_4O_ON_OPENAI);
    expect(result.current.isCopyShown).toBe(true);
    expect(priceOf(result.current.lines, "output_price")).toBe("12");
    expect(result.current.rowKind).toBe("fixed");
  });

  it("takes the source's new price where the copy is untouched, and keeps a price typed over", () => {
    const { result, rerender } = renderCopy(GPT_4O_ON_OPENAI);
    typeOver(result, "output_price", "12");

    rerender({
      ...GPT_4O_ON_OPENAI,
      sources: [
        { ...OPENAI, prices: { input_price: "3", output_price: "11" } },
      ],
    });

    expect(priceOf(result.current.lines, "input_price")).toBe("3");
    expect(priceOf(result.current.lines, "output_price")).toBe("12");
  });

  it("copies another row afresh when the target finds a different one", () => {
    const { result, rerender } = renderCopy(GPT_4O_ON_OPENAI);
    typeOver(result, "output_price", "13");

    rerender({
      ...GPT_4O_ON_OPENAI,
      target: { model: "gpt-4o", provider: "azure" },
    });

    expect(priceOf(result.current.lines, "input_price")).toBe("3");
    expect(priceOf(result.current.lines, "output_price")).toBe("12");
    expect(result.current.rateLines).toEqual([]);
    expect(result.current.rowKind).toBe("alias");
  });

  it("tells whether a provider finds a row for the model, and copies afresh once the copy is forgotten", () => {
    const { result, rerender } = renderCopy(GPT_4O_ON_OPENAI);
    typeOver(result, "output_price", "12");

    expect(
      result.current.findsCopy({ model: "gpt-4o", provider: "anthropic" }),
    ).toBe(false);
    expect(
      result.current.findsCopy({ model: "gpt-4o", provider: "openai" }),
    ).toBe(true);

    act(() => result.current.forgetCopy());
    rerender(GPT_4O_ON_OPENAI);

    expect(priceOf(result.current.lines, "output_price")).toBe("10");
    expect(result.current.rowKind).toBe("alias");
  });
});
