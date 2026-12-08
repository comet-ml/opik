import React from "react";
import { describe, expect, it, vi } from "vitest";
import { render } from "@testing-library/react";

import OpenRouterProviderLabel from "./OpenRouterProviderLabel";
import { OpenRouterRegion } from "@/types/providers";

const { useOpenRouterRegion } = vi.hoisted(() => ({
  useOpenRouterRegion: vi.fn(),
}));

vi.mock("@/api/provider-keys/useOpenRouterRegion", () => ({
  default: useOpenRouterRegion,
}));

describe("OpenRouterProviderLabel", () => {
  it.each<[OpenRouterRegion | undefined, string]>([
    ["eu", "OpenRouter (EU)"],
    ["us", "OpenRouter (US)"],
    ["global", "OpenRouter"],
    ["unknown", "OpenRouter"],
    [undefined, "OpenRouter"],
  ])("names OpenRouter on the %s region %s", (region, label) => {
    useOpenRouterRegion.mockReturnValue({
      data: region ? { region } : undefined,
    });

    const { container } = render(<OpenRouterProviderLabel />);

    expect(container).toHaveTextContent(label, { normalizeWhitespace: true });
    expect(container.textContent).toBe(label);
  });
});
