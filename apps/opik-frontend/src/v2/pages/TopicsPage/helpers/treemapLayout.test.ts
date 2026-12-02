import { describe, expect, it } from "vitest";
import {
  CELL_CONTENT,
  FULL_HEIGHT,
  FULL_WIDTH,
  getCellContent,
} from "./cellContent";
import { TreemapRect, treemapLayout } from "./treemapLayout";

const WIDTH = 544;
const HEIGHT = 506;
const GAP = 4;
const EPS = 1e-6;

const layout = (weights: number[], minArea = 0) =>
  treemapLayout(weights, { width: WIDTH, height: HEIGHT, gap: GAP, minArea });

// A cell's share of the box: its area with the gap given back.
const boxArea = (rect: TreemapRect) => (rect.width + GAP) * (rect.height + GAP);

const overlap = (a: TreemapRect, b: TreemapRect) => {
  const x = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x);
  const y = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y);
  return Math.max(0, x) * Math.max(0, y);
};

const WEIGHTS = [228, 71, 64, 58, 55, 30, 12, 8, 5, 2];

// The map's own minimum: room for a cell's chips.
const MAP_MIN_AREA = (FULL_WIDTH + GAP) * (FULL_HEIGHT + GAP);
// The top 10 topics of a project, by traces.
const TEN = [2374, 1781, 1632, 1187, 1039, 890, 742, 594, 593, 445];

const mapLayout = (weights: number[], width: number) =>
  treemapLayout(weights, {
    width,
    height: HEIGHT,
    gap: GAP,
    minArea: MAP_MIN_AREA,
  });

describe("treemapLayout", () => {
  it("fills the box: the cells and their gaps add up to it", () => {
    const rects = layout(WEIGHTS);
    const total = rects.reduce((acc, rect) => acc + boxArea(rect), 0);
    expect(total).toBeCloseTo((WIDTH + GAP) * (HEIGHT + GAP), 3);
  });

  it("keeps the outer cells flush with the edges", () => {
    const rects = layout(WEIGHTS);
    expect(Math.min(...rects.map((r) => r.x))).toBeCloseTo(0, 6);
    expect(Math.min(...rects.map((r) => r.y))).toBeCloseTo(0, 6);
    expect(Math.max(...rects.map((r) => r.x + r.width))).toBeCloseTo(WIDTH, 6);
    expect(Math.max(...rects.map((r) => r.y + r.height))).toBeCloseTo(
      HEIGHT,
      6,
    );
  });

  it("leaves no overlap and a gap between neighbours", () => {
    const rects = layout(WEIGHTS);
    rects.forEach((a, i) =>
      rects.slice(i + 1).forEach((b) => {
        expect(overlap(a, b)).toBe(0);
        const xGap = Math.max(b.x - (a.x + a.width), a.x - (b.x + b.width));
        const yGap = Math.max(b.y - (a.y + a.height), a.y - (b.y + b.height));
        expect(Math.max(xGap, yGap)).toBeGreaterThanOrEqual(GAP - EPS);
      }),
    );
  });

  it("keeps the order of the weights, from the top left, the first strip a row", () => {
    const rects = mapLayout(TEN, WIDTH);
    expect(rects).toHaveLength(TEN.length);
    expect(rects[0]).toMatchObject({ x: 0, y: 0 });
    expect(rects[1].y).toBeCloseTo(0, 6);
    expect(rects[1].x).toBeGreaterThan(rects[0].x);
  });

  it.each([544, 1100])(
    "leaves room under a two-line name for the chips, at %i px",
    (width) => {
      // Badge, a two-line name and two lines of chips need 104 px.
      mapLayout(TEN, width).forEach((r) =>
        expect(r.height + EPS).toBeGreaterThanOrEqual(104),
      );
    },
  );

  it("gives areas in proportion to the weights", () => {
    const rects = layout([300, 100, 50]);
    expect(boxArea(rects[0]) / boxArea(rects[1])).toBeCloseTo(3, 6);
    expect(boxArea(rects[1]) / boxArea(rects[2])).toBeCloseTo(2, 6);
  });

  it("returns no cells for no weight or no room", () => {
    expect(layout([])).toEqual([]);
    expect(treemapLayout([1], { width: 0, height: HEIGHT })).toEqual([]);
  });

  // At 1440 px the map is about 559 px wide; it narrows with the Ollie panel open and widens in one column.
  it.each([400, 559, 1392])(
    "shows every one of 10 topics with its metrics on a %ipx map",
    (width) => {
      expect(mapLayout(TEN, width).map(getCellContent)).toEqual(
        Array(10).fill(CELL_CONTENT.full),
      );
    },
  );

  it("gives a cell its name before it gives up another cell's metrics", () => {
    const contents = mapLayout(TEN, 300).map(getCellContent);
    expect(contents).not.toContain(CELL_CONTENT.badge);
    expect(contents).toContain(CELL_CONTENT.full);
  });

  it("lays out many topics quickly, filling the box without overlap", () => {
    const weights = Array.from({ length: 24 }, (_, i) => 1000 - i * 35);
    const started = performance.now();
    const rects = mapLayout(weights, WIDTH);
    expect(performance.now() - started).toBeLessThan(50);

    expect(rects).toHaveLength(24);
    const filled = rects.reduce((total, rect) => total + boxArea(rect), 0);
    expect(filled).toBeCloseTo((WIDTH + GAP) * (HEIGHT + GAP), 0);
    rects.forEach((a, i) =>
      rects
        .slice(i + 1)
        .forEach((b) => expect(overlap(a, b)).toBeLessThan(EPS)),
    );
  });

  it("keeps a tiny topic at the minimum area next to a huge one", () => {
    const minArea = 100 * 48;
    const rects = layout([10_000, 1, 1], minArea);
    rects.slice(1).forEach((rect) => {
      expect(boxArea(rect)).toBeGreaterThanOrEqual(minArea - EPS);
      expect(Math.min(rect.width, rect.height)).toBeGreaterThan(0);
    });
  });
});
