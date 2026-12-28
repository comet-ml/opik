export const OORT_COLOR_TOKENS = [
  "background/primary",
  "background/primary-active",
  "background/primary-hover",
  "background/secondary",
  "background/secondary-active",
  "background/secondary-hover",
  "background/subtle",
  "text/brand",
  "text/disabled",
  "text/on-action",
  "text/placeholder",
  "text/primary",
  "text/secondary",
  "icon/brand",
  "icon/on-action",
  "icon/on-color",
  "icon/primary",
  "icon/primary-active",
  "icon/primary-hover",
  "icon/secondary",
  "icon/secondary-active",
  "icon/secondary-hover",
  "border/default",
  "border/default-hover",
  "border/focus",
  "border/strong",
  "border/strong-hover",
  "action/primary",
  "action/primary-active",
  "action/primary-hover",
  "status/error/default",
  "status/error/mark",
  "status/error/text",
  "status/error/tile",
  "status/success/default",
  "status/success/mark",
  "status/success/text",
  "status/success/tile",
  "status/warning/default",
  "status/warning/mark",
  "status/warning/text",
  "status/warning/tile",
  "accent/cyan/mark",
  "accent/cyan/tile",
  "accent/fuchsia/mark",
  "accent/fuchsia/tile",
  "accent/lime/mark",
  "accent/lime/tile",
  "accent/pink/mark",
  "accent/pink/tile",
  "accent/teal/mark",
  "accent/teal/tile",
  "accent/violet/mark",
  "accent/violet/tile",
  "accent/yellow/mark",
  "accent/yellow/tile",
  "chart/error",
  "chart/grid",
  "chart/series-1",
  "chart/series-2",
  "chart/series-3",
  "chart/series-4",
  "chart/series-5",
  "chart/series-6",
  "chart/series-7",
  "chart/success",
  "chart/warning",
] as const;

export type OortColorToken = (typeof OORT_COLOR_TOKENS)[number];

export type OortUtility =
  | "backgroundColor"
  | "textColor"
  | "borderColor"
  | "divideColor"
  | "ringColor"
  | "outlineColor"
  | "fill"
  | "stroke";

const CLASS_PREFIX: Record<OortUtility, string> = {
  backgroundColor: "bg",
  textColor: "text",
  borderColor: "border",
  divideColor: "divide",
  ringColor: "ring",
  outlineColor: "outline",
  fill: "fill",
  stroke: "stroke",
};

const MARK_UTILITIES: OortUtility[] = [
  "backgroundColor",
  "textColor",
  "borderColor",
  "fill",
  "stroke",
];

export const oortCssVar = (token: OortColorToken) =>
  `--oort-${token.replaceAll("/", "-")}`;

// Leaves out the word the utility already says: text/primary is text-oort-primary.
// "oort-" has to stay while the old colors exist: bg-primary and text-primary are
// brand blue today, so the short names would recolor every screen that uses them.
export const oortKey = (token: OortColorToken) => {
  const parts = token.split("/");

  if (["background", "text", "border"].includes(parts[0])) {
    parts.shift();
  } else if (parts[parts.length - 1] === "text") {
    parts.pop();
  }

  return `oort-${parts.join("-")}`;
};

export const oortUtilities = (token: OortColorToken): OortUtility[] => {
  const parts = token.split("/");
  const group = parts[0];
  const role = parts[parts.length - 1];

  switch (group) {
    case "background":
    case "action":
      return ["backgroundColor"];
    case "text":
      return ["textColor"];
    case "icon":
      return ["textColor", "fill", "stroke"];
    case "border":
      return role === "focus"
        ? ["borderColor", "divideColor", "ringColor", "outlineColor"]
        : ["borderColor", "divideColor"];
    case "status":
    case "accent":
      if (role === "tile") return ["backgroundColor"];
      if (role === "text") return ["textColor"];
      return MARK_UTILITIES;
    case "chart":
      return role === "grid"
        ? ["borderColor", "stroke"]
        : ["backgroundColor", "fill", "stroke"];
    default:
      throw new Error(`Unknown Oort color group: ${token}`);
  }
};

export const oortClassNames = (token: OortColorToken) =>
  oortUtilities(token).map((u) => `${CLASS_PREFIX[u]}-${oortKey(token)}`);

export const oortThemeExtension = () => {
  const extension = Object.fromEntries(
    (Object.keys(CLASS_PREFIX) as OortUtility[]).map((u) => [u, {}]),
  ) as Record<OortUtility, Record<string, string>>;

  OORT_COLOR_TOKENS.forEach((token) => {
    oortUtilities(token).forEach((u) => {
      extension[u][oortKey(token)] =
        `hsl(var(${oortCssVar(token)}) / <alpha-value>)`;
    });
  });

  return extension;
};
