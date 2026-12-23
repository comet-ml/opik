import { describe, expect, it } from "vitest";

import { OORT_COLOR_TOKENS, oortClassNames } from "@/oort/tokens";
import { OORT_SWATCH_CLASS } from "./oortSwatchClasses";

describe("OORT_SWATCH_CLASS", () => {
  it("spells a registered class for every token", () => {
    expect(Object.keys(OORT_SWATCH_CLASS).sort()).toEqual(
      [...OORT_COLOR_TOKENS].sort(),
    );
    OORT_COLOR_TOKENS.forEach((token) => {
      expect(oortClassNames(token), token).toContain(OORT_SWATCH_CLASS[token]);
    });
  });
});
