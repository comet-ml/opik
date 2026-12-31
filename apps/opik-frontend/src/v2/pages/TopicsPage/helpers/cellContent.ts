// The size a cell needs for its share too: border and padding (18), the badge (16), a two-line name (36) and the
// share (18).
export const FULL_WIDTH = 120;
export const FULL_HEIGHT = 88;

const NAME_WIDTH = 72;
const NAME_HEIGHT = 44;

// The height a cell needs to show a three-line name with its share: border and padding (18), the badge (16), the name
// (52) and the share (18). FULL_HEIGHT assumes a two-line name.
export const ROOMY_HEIGHT = 104;

// Below this width a two-line name cuts most names after a word or two, so the name gets a third line when the cell is
// tall enough for it. A wider cell fits names like "Medical Equipment Requests" in two.
export const THREE_LINE_NAME_MAX_WIDTH = 140;
// Border and padding (18), the badge (16), the name row's top padding (4), three name lines (48) and the share
// row's padding, which stays when the share is dropped (4). A shorter cell has nothing left to drop for the third line.
export const THREE_LINE_NAME_MIN_HEIGHT = 90;

export const getNameLines = ({
  width,
  height,
}: {
  width: number;
  height: number;
}) =>
  width < THREE_LINE_NAME_MAX_WIDTH && height >= THREE_LINE_NAME_MIN_HEIGHT
    ? 3
    : 2;

export enum CELL_CONTENT {
  full = "full",
  name = "name",
  badge = "badge",
}

// What fits in a cell: badge, name and share; badge and name; or the badge alone.
export const getCellContent = ({
  width,
  height,
}: {
  width: number;
  height: number;
}) => {
  if (width >= FULL_WIDTH && height >= FULL_HEIGHT) return CELL_CONTENT.full;
  if (width >= NAME_WIDTH && height >= NAME_HEIGHT) return CELL_CONTENT.name;
  return CELL_CONTENT.badge;
};
