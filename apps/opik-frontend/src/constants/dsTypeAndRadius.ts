const TYPE_STYLES = [
  "heading-1",
  "heading-2",
  "heading-3",
  "body-medium",
  "body-medium-strong",
  "body-small",
  "body-small-strong",
  "caption",
];

const RADII = ["0", "1", "2", "4", "6", "8", "12", "16", "full"];

export const DS_FONT_SIZE = Object.fromEntries(
  TYPE_STYLES.map((name) => [
    `ds-${name}`,
    [
      `var(--ds-font-${name}-size)`,
      {
        lineHeight: `var(--ds-font-${name}-line-height)`,
        fontWeight: `var(--ds-font-${name}-weight)`,
        letterSpacing: "0em",
      },
    ],
  ]),
);

export const DS_BORDER_RADIUS = Object.fromEntries(
  RADII.map((name) => [`ds-${name}`, `var(--ds-radius-${name})`]),
);
