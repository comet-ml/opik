import { describe, expect, it } from "vitest";
import { PROVIDERS } from "@/constants/providers";
import { PROVIDER_TYPE } from "@/types/providers";
import { CatalogType } from "@/lib/model-prices";
import { priceFromLabelOf, providerIconOf, typeDescriptionOf } from "./format";

describe("providerIconOf", () => {
  it("uses the provider's own icon", () => {
    expect(providerIconOf("openai")).toBe(
      PROVIDERS[PROVIDER_TYPE.OPEN_AI].icon,
    );
  });

  it.each([
    ["vertex_ai-language-models", PROVIDER_TYPE.VERTEX_AI],
    ["vertex_ai-anthropic_models", PROVIDER_TYPE.VERTEX_AI],
    ["bedrock", PROVIDER_TYPE.BEDROCK],
    ["bedrock_converse", PROVIDER_TYPE.BEDROCK],
    ["ollama_chat", PROVIDER_TYPE.OLLAMA],
  ])("uses one icon for the %s family", (provider, family) => {
    expect(providerIconOf(provider)).toBe(PROVIDERS[family].icon);
  });

  it("has no icon for a provider Opik doesn't know", () => {
    expect(providerIconOf("acme")).toBeUndefined();
    expect(providerIconOf("")).toBeUndefined();
  });
});

describe("typeDescriptionOf", () => {
  it("describes each type, names the row that prices a default, and leaves a newer type to its label", () => {
    expect(typeDescriptionOf({ type: "default" })).toBe("Opik's public price");
    expect(
      typeDescriptionOf({
        type: "override",
        builtIn: {
          model: "gpt-4o",
          provider: "openai",
          input_price: "2.5",
          output_price: "10",
        },
      }),
    ).toBe(
      "Your price, used instead of Opik's (input $2.50, output $10.00 per 1M tokens)",
    );
    expect(typeDescriptionOf({ type: "custom" })).toBe(
      "A model Opik has no price for, priced by your organization",
    );
    expect(
      typeDescriptionOf({
        type: "alias",
        row: {
          model: "ours",
          provider: "",
          kind: "alias",
          alias_of: { model: "gpt-4o-mini", provider: "openai" },
        },
      }),
    ).toBe("Uses gpt-4o-mini's prices");
    expect(
      typeDescriptionOf({
        type: "default",
        pricedBy: { model: "gpt-4o", provider: "openai" },
      }),
    ).toBe("Priced by your row gpt-4o (openai)");
    expect(
      typeDescriptionOf({ type: "shared" as CatalogType }),
    ).toBeUndefined();
  });
});

describe("priceFromLabelOf", () => {
  it("names the row that prices a default, an alias's target, or the type", () => {
    expect(
      priceFromLabelOf({
        type: "default",
        pricedBy: { model: "gpt-4o-mini", provider: "openai" },
      }),
    ).toBe("Your row gpt-4o-mini");
    expect(
      priceFromLabelOf({
        type: "alias",
        row: {
          model: "ours",
          kind: "alias",
          alias_of: { model: "gpt-4o-mini" },
        },
      }),
    ).toBe("gpt-4o-mini");
    expect(priceFromLabelOf({ type: "default" })).toBe("Opik");
  });
});
