import { describe, expect, it } from "vitest";
import { PROVIDERS } from "@/constants/providers";
import { PROVIDER_TYPE } from "@/types/providers";
import { formatPrice, providerIconOf } from "./format";

describe("formatPrice", () => {
  it("groups thousands and keeps two to four decimals from $1 up", () => {
    expect(formatPrice("3200")).toBe("$3,200.00");
    expect(formatPrice("1250000.5")).toBe("$1,250,000.50");
    expect(formatPrice("1.25")).toBe("$1.25");
    expect(formatPrice("3.375")).toBe("$3.375");
    expect(formatPrice("1.23456")).toBe("$1.2346");
  });

  it("keeps three to four decimals below $1 and two significant digits below $0.001", () => {
    expect(formatPrice("0.15")).toBe("$0.150");
    expect(formatPrice("0.0375")).toBe("$0.0375");
    expect(formatPrice("0.114285714286")).toBe("$0.1143");
    expect(formatPrice("0")).toBe("$0.000");
    expect(formatPrice("0.00012")).toBe("$0.00012");
  });

  it("writes a price below $0.001 as plain decimals, not in exponent form", () => {
    expect(formatPrice("0.0000005")).toBe("$0.0000005");
    expect(formatPrice("0.00012")).toBe("$0.00012");
  });

  it("returns nothing for a missing price", () => {
    expect(formatPrice(undefined)).toBeUndefined();
    expect(formatPrice("")).toBeUndefined();
  });
});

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
