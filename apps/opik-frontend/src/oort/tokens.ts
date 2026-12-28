import colors from "./colors.json";

export type OortColorToken = keyof typeof colors.tokens;
export type OortMode = "light" | "dark";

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

export const OORT_COLOR_TOKENS = Object.keys(colors.tokens) as OortColorToken[];

export const oortHex = (token: OortColorToken, mode: OortMode) =>
  colors.tokens[token][mode];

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

const round2 = (value: number) => Math.round(value * 100) / 100;

export const hexToHslChannels = (hex: string) => {
  const [r, g, b] = [1, 3, 5].map(
    (i) => parseInt(hex.slice(i, i + 2), 16) / 255,
  );
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;
  const d = max - min;
  let h = 0;
  let s = 0;

  if (d !== 0) {
    s = d / (1 - Math.abs(2 * l - 1));
    if (max === r) h = ((g - b) / d) % 6;
    else if (max === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h *= 60;
    if (h < 0) h += 360;
  }

  return `${round2(h)} ${round2(s * 100)}% ${round2(l * 100)}%`;
};

export const oortCssVariables = (mode: OortMode) =>
  Object.fromEntries(
    OORT_COLOR_TOKENS.map((token) => [
      oortCssVar(token),
      hexToHslChannels(oortHex(token, mode)),
    ]),
  );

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
