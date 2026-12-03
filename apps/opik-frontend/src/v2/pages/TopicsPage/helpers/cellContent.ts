// The size a cell needs for its chips too, on two lines: border and padding (18), the badge (16), a one-line name (20)
// and the chips (34).
export const FULL_WIDTH = 120;
export const FULL_HEIGHT = 88;

const NAME_WIDTH = 72;
const NAME_HEIGHT = 44;

// The height a cell needs to show a two-line name with its chips: border and padding (18), the badge (16), the name
// (36) and two lines of chips (34). FULL_HEIGHT assumes a one-line name.
export const ROOMY_HEIGHT = 104;

export enum CELL_CONTENT {
  full = "full",
  name = "name",
  badge = "badge",
}

// What fits in a cell: badge, name and chips; badge and name; or the badge alone.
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
