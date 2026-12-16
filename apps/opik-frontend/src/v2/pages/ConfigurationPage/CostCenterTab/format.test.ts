import { describe, expect, it } from "vitest";
import { PROVIDERS } from "@/constants/providers";
import { PROVIDER_TYPE } from "@/types/providers";
import { CatalogType } from "@/lib/model-prices";
import { providerIconOf, typeDescriptionOf } from "./format";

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
    expect(typeDescriptionOf({ type: "default" })).toBe(
      "Built-in price from Opik",
    );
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
