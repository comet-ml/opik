import sum from "lodash/sum";
import {
  CELL_CONTENT,
  getCellContent,
  ROOMY_HEIGHT,
} from "@/v2/pages/TopicsPage/helpers/cellContent";

export type TreemapRect = {
  x: number;
  y: number;
  width: number;
  height: number;
};

type TreemapOptions = {
  width: number;
  height: number;
  gap?: number;
  // Each cell gets at least this area (px², gap included), so small topics are a little larger than their share.
  minArea?: number;
};

// Areas proportional to the weights, each at least minArea; the rest is shared by weight among the others.
const scaleAreas = (
  weights: number[],
  total: number,
  minArea: number,
): number[] => {
  if (!weights.length) return [];
  if (minArea * weights.length >= total) {
    return weights.map(() => total / weights.length);
  }
  const fixed = new Set<number>();
  for (;;) {
    const freeWeight = sum(weights.filter((_, i) => !fixed.has(i)));
    const freeArea = total - fixed.size * minArea;
    const next = weights.findIndex(
      (w, i) => !fixed.has(i) && (w / freeWeight) * freeArea < minArea,
    );
    if (next === -1) {
      return weights.map((w, i) =>
        fixed.has(i) ? minArea : (w / freeWeight) * freeArea,
      );
    }
    fixed.add(next);
  }
};

// A strip of cells: a row on top of the space left, or a column on its left.
type Strip = { start: number; end: number; area: number; isRow: boolean };

const stripThickness = (strip: Strip, box: TreemapRect) =>
  strip.area / (strip.isRow ? box.width : box.height);

const restOfBox = (box: TreemapRect, thickness: number, isRow: boolean) =>
  isRow
    ? { ...box, y: box.y + thickness, height: box.height - thickness }
    : { ...box, x: box.x + thickness, width: box.width - thickness };

const placeStrip = (areas: number[], strip: Strip, box: TreemapRect) => {
  const thickness = stripThickness(strip, box);
  const cells: TreemapRect[] = [];
  let offset = 0;
  for (let i = strip.start; i < strip.end; i++) {
    const length = areas[i] / thickness;
    cells.push(
      strip.isRow
        ? { x: box.x + offset, y: box.y, width: length, height: thickness }
        : { x: box.x, y: box.y + offset, width: thickness, height: length },
    );
    offset += length;
  }
  return { cells, rest: restOfBox(box, thickness, strip.isRow) };
};

// How bad a layout is, compared in order: cells without their metrics (a cell without its name counts far more), then
// cells where a three-line name would push the share past the bottom edge, then how far the cells are from square, weighted by area.
type Cost = { content: number; aspect: number };

// Float noise in the cost sums, so equal costs compare as equal.
const EPSILON = 1e-9;

// A cell that shows everything but has no room for a three-line name.
const CROWDED = 0.01;

const CONTENT_COST: Record<CELL_CONTENT, number> = {
  [CELL_CONTENT.full]: 0,
  [CELL_CONTENT.name]: 1,
  [CELL_CONTENT.badge]: 100,
};

const contentCost = (width: number, height: number) => {
  const content = getCellContent({ width, height });
  if (content === CELL_CONTENT.full && height < ROOMY_HEIGHT) return CROWDED;
  return CONTENT_COST[content];
};

const addStripCost = (
  areas: number[],
  strip: Strip,
  box: TreemapRect,
  gap: number,
  cost: Cost,
): Cost => {
  const thickness = stripThickness(strip, box);
  let { content, aspect } = cost;
  for (let i = strip.start; i < strip.end; i++) {
    const length = areas[i] / thickness;
    const width = strip.isRow ? length : thickness;
    const height = strip.isRow ? thickness : length;
    content += contentCost(width - gap, height - gap);
    aspect += width * height * Math.max(width / height, height / width);
  }
  return { content, aspect };
};

const isLower = (a: Cost, b: Cost) =>
  a.content !== b.content
    ? a.content < b.content
    : a.aspect < b.aspect - EPSILON;

// A strip holds at most this many cells.
const MAX_STRIP = 4;

// The first strip is a row along the top, as in the design; the space below it takes rows or columns.
const FIRST_STRIP = [true];
const NEXT_STRIP = [true, false];

// The exhaustive search below grows fast with the cell count (about 2 ms for 10 cells, 50 ms for 20). Above this
// many cells the layout takes the greedy strips instead.
const MAX_SEARCH_CELLS = 12;

const worstAspect = (areas: number[], strip: Strip, box: TreemapRect) => {
  const thickness = stripThickness(strip, box);
  let worst = 0;
  for (let i = strip.start; i < strip.end; i++) {
    const length = areas[i] / thickness;
    worst = Math.max(worst, length / thickness, thickness / length);
  }
  return worst;
};

// Squarified strips: each strip lies along the shorter side of the space left (the first one is a row) and takes the
// next cell while that keeps its cells squarer.
const greedyStrips = (areas: number[], box: TreemapRect, gap: number) => {
  const strips: Strip[] = [];
  let cost: Cost = { content: 0, aspect: 0 };
  let rest = box;
  let start = 0;
  while (start < areas.length) {
    const isRow = start === 0 || rest.width < rest.height;
    let strip: Strip = { start, end: start + 1, area: areas[start], isRow };
    while (strip.end < areas.length && strip.end - start < MAX_STRIP) {
      const longer = {
        ...strip,
        end: strip.end + 1,
        area: strip.area + areas[strip.end],
      };
      if (worstAspect(areas, longer, rest) > worstAspect(areas, strip, rest)) {
        break;
      }
      strip = longer;
    }
    strips.push(strip);
    cost = addStripCost(areas, strip, rest, gap, cost);
    rest = restOfBox(rest, stripThickness(strip, rest), isRow);
    start = strip.end;
  }
  return { strips, cost };
};

// The best split of the ordered cells into strips of 1 to MAX_STRIP cells: the fewest cells without their metrics,
// then the squarest cells. Branches that already cost more than the best are cut.
const searchStrips = (areas: number[], box: TreemapRect, gap: number) => {
  if (areas.length > MAX_SEARCH_CELLS) return greedyStrips(areas, box, gap);
  let best: { strips: Strip[]; cost: Cost } | null = null;
  const strips: Strip[] = [];

  const visit = (start: number, rest: TreemapRect, cost: Cost) => {
    if (best && best.cost.content < cost.content - EPSILON) return;
    if (start === areas.length) {
      if (!best || isLower(cost, best.cost))
        best = { strips: [...strips], cost };
      return;
    }
    const last = Math.min(areas.length, start + MAX_STRIP);
    let area = 0;
    for (let end = start + 1; end <= last; end++) {
      area += areas[end - 1];
      for (const isRow of start === 0 ? FIRST_STRIP : NEXT_STRIP) {
        const strip = { start, end, area, isRow };
        strips.push(strip);
        visit(
          end,
          restOfBox(rest, stripThickness(strip, rest), isRow),
          addStripCost(areas, strip, rest, gap, cost),
        );
        strips.pop();
      }
    }
  };

  visit(0, box, { content: 0, aspect: 0 });
  return best!;
};

const placeStrips = (areas: number[], strips: Strip[], box: TreemapRect) => {
  let rest = box;
  return strips.flatMap((strip) => {
    const placed = placeStrip(areas, strip, rest);
    rest = placed.rest;
    return placed.cells;
  });
};

// Larger minimum areas, tried in turn until every cell shows its metrics: each makes small topics bigger than their
// share, so the smallest that works is kept.
const MIN_AREA_FACTORS = [1, 1.25, 1.5, 2];

// The gap sits only between cells, so the outer cells are flush with the edges.
export const treemapLayout = (
  weights: number[],
  { width, height, gap = 0, minArea = 0 }: TreemapOptions,
): TreemapRect[] => {
  if (!weights.length || width <= 0 || height <= 0) return [];

  // Lay out in a box one gap larger, then take the gap off each cell.
  const box = { x: 0, y: 0, width: width + gap, height: height + gap };
  const total = box.width * box.height;

  let best: { areas: number[]; strips: Strip[]; cost: Cost } | null = null;
  for (const factor of MIN_AREA_FACTORS) {
    if (factor > 1 && minArea * factor * weights.length > total) break;
    const areas = scaleAreas(weights, total, minArea * factor);
    const found = searchStrips(areas, box, gap);
    if (!best || found.cost.content < best.cost.content) {
      best = { areas, ...found };
    }
    if (best.cost.content < CROWDED / 2) break;
  }

  return placeStrips(best!.areas, best!.strips, box).map((cell) => ({
    x: cell.x,
    y: cell.y,
    width: Math.max(0, cell.width - gap),
    height: Math.max(0, cell.height - gap),
  }));
};
