import { WIDGET_GRID } from "./guidance.js";
import {
  LIBRARIES,
  MAX_HTML_LENGTH,
  SUMMARY_MAX_LENGTH,
  type Library,
} from "./view.js";

export interface AuthoredView {
  html: string;
  summary: string;
  columns: number;
  rows: number;
  libraries: Library[];
}

export const OUTPUT_SCHEMA = {
  type: "object",
  properties: {
    html: {
      type: "string",
      minLength: 1,
      maxLength: MAX_HTML_LENGTH,
      description:
        "The view itself, body content only, as the guidance describes.",
    },
    summary: {
      type: "string",
      minLength: 1,
      maxLength: SUMMARY_MAX_LENGTH,
      description: `One line of at most ${SUMMARY_MAX_LENGTH} characters saying what the view shows, e.g. "Daily cost by model as stacked bars". It becomes the summary of the saved version.`,
    },
    columns: {
      type: "integer",
      minimum: 1,
      maximum: WIDGET_GRID.columns,
      description:
        "How many columns of the dashboard grid the widget takes, as the guidance describes.",
    },
    rows: {
      type: "integer",
      minimum: 1,
      maximum: WIDGET_GRID.max_rows,
      description: "How many rows of the dashboard grid the widget takes.",
    },
    libraries: {
      type: "array",
      items: { type: "string", enum: [...LIBRARIES] },
      uniqueItems: true,
      description: `The names of the libraries the view uses, from ${LIBRARIES.map((name) => `"${name}"`).join(", ")}; an empty list when it uses none.`,
    },
  },
  required: ["html", "summary", "columns", "rows", "libraries"],
  additionalProperties: false,
} as const;

export const OUTPUT_SHAPE = [
  "## Output shape",
  "Return the view as these fields:",
  ...Object.entries(OUTPUT_SCHEMA.properties).map(
    ([name, field]) => `- ${name}: ${field.description}`,
  ),
].join("\n");

export const REPAIR_TEMPLATE = [
  "## Repair",
  "The view below failed when Opik rendered it. Fix the cause and return the whole view again in the same output shape.",
  "- Change only what the error requires. Keep what the view shows, its layout and its inputs.",
  "- An error that names an undefined global usually means a name is misspelt or a library is missing: list in libraries every library the html calls.",
  "- An error about a missing property usually means a column the view reads is missing, null or named differently in the data: guard it and show a short message instead of throwing.",
  "",
  "Error:",
  "{{error}}",
  "",
  "Previous html:",
  "{{html}}",
].join("\n");
