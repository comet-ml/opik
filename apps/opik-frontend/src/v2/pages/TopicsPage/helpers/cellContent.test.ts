import { describe, expect, it } from "vitest";
import { CELL_CONTENT, getCellContent, getNameLines } from "./cellContent";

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

describe("getNameLines", () => {
  it.each([
    [{ width: 72, height: 200 }, 3],
    [{ width: 139, height: 90 }, 3],
    [{ width: 139, height: 89 }, 2],
    [{ width: 100, height: 78 }, 2],
    [{ width: 140, height: 200 }, 2],
    [{ width: 300, height: 200 }, 2],
  ])("%o shows %i name lines", (size, lines) => {
    expect(getNameLines(size)).toBe(lines);
  });
});
