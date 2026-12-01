type SparklinePaths = { line: string; area: string };

// SVG paths for values spread over the width, scaled to the largest. A null is a day before labelled_from: those
// days are dropped, so the line starts at the first labelled day and spans the full width. One day is a flat line.
export const getSparklinePaths = (
  values: (number | null)[],
  width: number,
  height: number,
): SparklinePaths => {
  const days = values.filter((value) => value !== null);
  if (!days.length) return { line: "", area: "" };

  const max = Math.max(1, ...days);
  const points = (days.length > 1 ? days : [days[0], days[0]]).map(
    (value, i, all) => [
      (i * width) / (all.length - 1),
      height - (value / max) * height,
    ],
  );
  const line = points.map(([x, y], i) => `${i ? "L" : "M"}${x} ${y}`).join(" ");
  return { line, area: `${line} L${width} ${height} L0 ${height} Z` };
};
