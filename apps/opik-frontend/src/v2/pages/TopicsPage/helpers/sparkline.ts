type SparklinePaths = { line: string; area: string };

// SVG paths for values spread over the width, scaled to the largest. A null is a day before labelled_from: those
// days are dropped, so the line starts at the first labelled day and spans the full width. One day is a flat line.
export const getSparklinePaths = (
  values: (number | null)[],
  width: number,
  height: number,
): SparklinePaths => {
  const counts = values.filter((value) => value !== null);
  if (!counts.length) return { line: "", area: "" };

  const max = Math.max(1, ...counts);
  const spread = counts.length > 1 ? counts : [counts[0], counts[0]];
  const points = spread.map((value, i) => [
    (i * width) / (spread.length - 1),
    height - (value / max) * height,
  ]);
  const line = points.map(([x, y], i) => `${i ? "L" : "M"}${x} ${y}`).join(" ");
  return { line, area: `${line} L${width} ${height} L0 ${height} Z` };
};
