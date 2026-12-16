import { changedFields, isPriceEdited, isSetAside, multipliedBy } from "./rows";
import type { ModelPriceRow } from "./types";

const alias = (model: string, provider: string): ModelPriceRow => ({
  model: "my-model",
  provider: "openai",
  kind: "alias",
  alias_of: { model, provider },
});

describe("changedFields", () => {
  it("sees an alias target change even when a name contains a |", () => {
    const saved = alias("a|b", "c");
    const edited = alias("a", "b|c");

    expect(changedFields(saved, edited)).toEqual({
      alias_of: { model: "a", provider: "b|c" },
    });
  });

  it("ignores surrounding spaces in the alias target", () => {
    expect(
      changedFields(alias("gpt-4o", "openai"), alias(" gpt-4o ", "openai ")),
    ).toEqual({});
  });
});

describe("isPriceEdited", () => {
  it("compares prices as numbers written out, not as typed", () => {
    expect(isPriceEdited("1.50", "1.5")).toBe(false);
    expect(isPriceEdited(" 2 ", "2.0")).toBe(false);
    expect(isPriceEdited("1.5", "1.6")).toBe(true);
    expect(isPriceEdited(undefined, "")).toBe(false);
    expect(isPriceEdited(undefined, "0")).toBe(true);
  });
});

describe("isSetAside", () => {
  it("is a fixed row that shows no token price and no custom rate", () => {
    const fixed: ModelPriceRow = {
      model: "gpt-4o",
      provider: "openai",
      kind: "fixed",
    };

    expect(isSetAside(fixed)).toBe(true);
    expect(isSetAside({ ...fixed, input_price: "0" })).toBe(false);
    expect(
      isSetAside({
        ...fixed,
        custom_rates: [{ field_key: "web_search_requests", rate: "10" }],
      }),
    ).toBe(false);
    expect(isSetAside(alias("gpt-4o-mini", "openai"))).toBe(false);
  });
});

describe("multipliedBy", () => {
  it("multiplies exactly, where float math would drift", () => {
    expect(0.07 * 3).not.toBe(0.21);
    expect(multipliedBy("0.07", 3)).toBe("0.21");
    expect(multipliedBy("0.1", 3)).toBe("0.3");
    expect(multipliedBy("0.0000000000125", 1_000_000)).toBe("0.0000125");
    expect(multipliedBy("12", 1000)).toBe("12000");
  });
});
