import { describe, expect, it } from "vitest";
import { CELL_CONTENT, getCellContent } from "./cellContent";

describe("getCellContent", () => {
  it.each([
    [{ width: 120, height: 88 }, CELL_CONTENT.full],
    [{ width: 300, height: 87 }, CELL_CONTENT.name],
    [{ width: 119, height: 200 }, CELL_CONTENT.name],
    [{ width: 71, height: 100 }, CELL_CONTENT.badge],
    [{ width: 300, height: 43 }, CELL_CONTENT.badge],
  ])("%o shows %s", (size, content) => {
    expect(getCellContent(size)).toBe(content);
  });
});
