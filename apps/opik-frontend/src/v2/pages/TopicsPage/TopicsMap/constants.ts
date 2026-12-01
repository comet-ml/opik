import {
  FULL_HEIGHT,
  FULL_WIDTH,
} from "@/v2/pages/TopicsPage/helpers/cellContent";

export const MAP_HEIGHT = 506;
export const MAP_GAP = 4;
// Every cell has room for its badge, name and chips.
export const MIN_CELL_AREA = (FULL_WIDTH + MAP_GAP) * (FULL_HEIGHT + MAP_GAP);
