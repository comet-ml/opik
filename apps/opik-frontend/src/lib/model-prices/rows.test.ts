import { changedFields, isSetAside } from "./rows";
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
