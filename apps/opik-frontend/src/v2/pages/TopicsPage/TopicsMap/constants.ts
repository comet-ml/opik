import {
  FULL_HEIGHT,
  FULL_WIDTH,
} from "@/v2/pages/TopicsPage/helpers/cellContent";

export const MAP_HEIGHT = 506;
// On a small screen the map takes the page's width, so it is a little taller.
export const SMALL_MAP_HEIGHT = 560;
export const MAP_GAP = 4;
// Every cell has room for its badge, name and chips.
export const MIN_CELL_AREA = (FULL_WIDTH + MAP_GAP) * (FULL_HEIGHT + MAP_GAP);

export const getMapHeight = (isWide: boolean) =>
  isWide ? MAP_HEIGHT : SMALL_MAP_HEIGHT;
