import { type ClassValue, clsx } from "clsx";
import isObject from "lodash/isObject";
import isArray from "lodash/isArray";
import last from "lodash/last";
import get from "lodash/get";
import round from "lodash/round";
import isUndefined from "lodash/isUndefined";
import isNumber from "lodash/isNumber";
import isInteger from "lodash/isInteger";
import times from "lodash/times";
import sample from "lodash/sample";
import mapKeys from "lodash/mapKeys";
import snakeCase from "lodash/snakeCase";
import isString from "lodash/isString";
import isPlainObject from "lodash/isPlainObject";
import mapValues from "lodash/mapValues";
import pickBy from "lodash/pickBy";
import isEqual from "lodash/isEqual";
import { extendTailwindMerge } from "tailwind-merge";
import { v4 as uuidv4 } from "uuid";
import { DS_BORDER_RADIUS, DS_FONT_SIZE } from "@/constants/dsTypeAndRadius";
import { DEFAULT_WORKSPACE_NAME } from "@/constants/user";
import { JsonNode } from "@/types/shared";

// Without these names tailwind-merge takes text-ds-body-small for a color, and
// drops it or the text color next to it.
const twMerge = extendTailwindMerge({
  extend: {
    classGroups: { "font-size": [{ text: Object.keys(DS_FONT_SIZE) }] },
    theme: { borderRadius: Object.keys(DS_BORDER_RADIUS) },
  },
});

const BASE_DOCUMENTATION_URL = "https://www.comet.com/docs/opik";

export const buildDocsUrl = (path: string = "", hash: string = "") => {
  return `${BASE_DOCUMENTATION_URL}${path}?from=llm${hash}`;
};

export const buildDocsMarkdownUrl = (path: string = "") => {
  return `${BASE_DOCUMENTATION_URL}${path}.md`;
};

export const buildFullBaseUrl = () => {
  return new URL(import.meta.env.VITE_BASE_URL, location.origin).toString();
};

export const isSameDomainUrl = (url: string) => {
  try {
    const resolvedUrl = new URL(url, window.location.href);
    const originUrl = window.location;

    return (
      resolvedUrl.protocol === originUrl.protocol &&
      resolvedUrl.hostname === originUrl.hostname &&
      resolvedUrl.port === originUrl.port
    );
  } catch (e) {
    return false;
  }
};

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

export const isStringMarkdown = (string: unknown): boolean => {
  if (!isString(string)) {
    return false;
  }

  if (string.length < 3) {
    return false;
  }

  // Check if it's JSON first - JSON should not be treated as markdown
  try {
    const trimmed = string.trim();
    if (
      (trimmed.startsWith("{") && trimmed.endsWith("}")) ||
      (trimmed.startsWith("[") && trimmed.endsWith("]"))
    ) {
      JSON.parse(trimmed);
      return false;
    }
  } catch {
    // Not valid JSON, continue to markdown checks
  }

  // More comprehensive regex patterns for markdown detection
  const markdownPatterns = [
    // Headers (h1-h6)
    /^#{1,6}\s+.+$/m,

    // Emphasis (bold, italic, strikethrough)
    /(\*\*|__).+?(\*\*|__)/, // bold
    /(\*|_).+?(\*|_)/, // italic
    /~~.+?~~/, // strikethrough

    // Links and images
    /\[.+?\]\(.+?\)/, // links
    /!\[.+?\]\(.+?\)/, // images

    // Lists
    /^(\s*[*\-+]\s+.+)$/m, // unordered lists
    /^(\s*\d+\.\s+.+)$/m, // ordered lists

    // Blockquotes
    /^>\s+.+$/m, // blockquotes

    // Code
    /```[\s\S]*?```/, // code blocks
    /`[^`]+`/, // inline code

    // Tables
    /^\|.+\|\s*$/m, // table rows
    /^[|\-:\s]+$/m, // table separators

    // Horizontal rules
    /^(\*{3,}|-{3,}|_{3,})$/m, // hr

    // Task lists
    /^\s*[*\-+]\s+\[[ xX]]\s+.+$/m, // task lists

    // Definition lists
    /^.+?\n:\s+.+$/m, // definition lists

    // Footnote references and definitions
    /\[\^.+?]/, // footnote references
    /^\[\^.+?]:/m, // footnote definitions
  ];

  return markdownPatterns.some((pattern) => pattern.test(string));
};

export const isValidJsonObject = (string: string) => {
  let json = null;
  try {
    json = JSON.parse(string);
  } catch (e) {
    return false;
  }

  return json && isObject(json);
};

export const safelyParseJSON = (string: string, silent = false) => {
  try {
    return JSON.parse(string);
  } catch (e) {
    if (!silent) console.error(e);
    return {};
  }
};

export type JSONPathPart = { key: string } | { index: number };

const PATH_SYNTAX_CHARS = /[.[\]]/;

const quoteKey = (key: string): string =>
  `["${key.replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"]`;

const isIndex = (part: JSONPathPart): part is { index: number } =>
  "index" in part;

export enum JSON_PATH_FORMAT {
  dot = "dot",
  bracket = "bracket",
}

export const buildJSONPath = (
  parts: JSONPathPart[],
  format: JSON_PATH_FORMAT,
  root = "",
): string => {
  const bracketKeys =
    format === JSON_PATH_FORMAT.bracket &&
    parts.some((part) => !isIndex(part) && PATH_SYNTAX_CHARS.test(part.key));
  let out = "";
  for (const part of parts) {
    if (isIndex(part)) {
      out +=
        !out && !root && format === JSON_PATH_FORMAT.dot
          ? `${part.index}`
          : `[${part.index}]`;
    } else if (bracketKeys) {
      out += quoteKey(part.key);
    } else {
      out += out ? `.${part.key}` : part.key;
    }
  }
  if (!root || !parts.length) return root || out;
  return isIndex(parts[0]) && !bracketKeys ? `${root}${out}` : `${root}.${out}`;
};

export const getJSONPaths = (
  node: JsonNode,
  previousPath: string = "",
  results: string[] = [],
  includeIntermediateNodes: boolean = false,
  format: JSON_PATH_FORMAT = JSON_PATH_FORMAT.dot,
) => {
  const bracket = format === JSON_PATH_FORMAT.bracket;
  const walk = (
    current: JsonNode,
    path: string,
    quotedPath: string,
    needsQuoting: boolean,
  ) => {
    if (!isObject(current) && !isArray(current)) return;
    const inArray = isArray(current);
    for (const key in current) {
      const value = get(current, key);
      const nextPath = path
        ? inArray
          ? `${path}[${key}]`
          : `${path}.${key}`
        : key;
      const nextQuotedPath = bracket
        ? quotedPath + (inArray ? `[${key}]` : quoteKey(key))
        : "";
      const nextNeedsQuoting =
        needsQuoting || (bracket && !inArray && PATH_SYNTAX_CHARS.test(key));
      const isNode = isObject(value) || isArray(value);
      if (!isNode || includeIntermediateNodes) {
        results.push(
          !nextNeedsQuoting
            ? nextPath
            : previousPath
              ? `${previousPath}.${nextQuotedPath}`
              : nextQuotedPath,
        );
      }
      if (isNode) walk(value, nextPath, nextQuotedPath, nextNeedsQuoting);
    }
  };
  walk(node, previousPath, "", false);
  return results;
};

export const getTextWidth = (
  text: string[],
  properties: {
    font?: string;
  } = {},
) => {
  const canvas = document.createElement("canvas");
  const context = canvas.getContext("2d") as CanvasRenderingContext2D;

  if (properties.font) {
    context.font = properties.font;
  }

  return text.map((v) => context.measureText(v).width);
};

export const toString = (value?: string | number | boolean | null) =>
  isUndefined(value) ? "" : String(value);

export const maskAPIKey = (apiKey: string = "") =>
  `${apiKey.substring(0, 6)}*****************`;

export const generateRandomString = (length: number = 6): string => {
  const characters =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
  return times(length, () => sample(characters)).join("");
};

export const getAlphabetLetter = (i: number) => {
  const characters =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

  return characters.charAt(i % characters.length);
};

export const snakeCaseObj = <T extends object>(obj: T) => {
  return mapKeys(obj, (_, key) => snakeCase(key));
};

export const calculateWorkspaceName = (
  workspaceName: string,
  defaultName = "Personal",
) => (workspaceName === DEFAULT_WORKSPACE_NAME ? defaultName : workspaceName);

export const extractIdFromLocation = (location: string) =>
  last(location?.split("/"));

export const formatNumericData = (value: number, precision = 2) =>
  String(round(value, precision));

export const formatCount = (
  count: number,
  unit?: string,
  formatNumber: (count: number) => string = String,
) =>
  unit
    ? `${formatNumber(count)} ${unit}${count === 1 ? "" : "s"}`
    : formatNumber(count);

export const padDecimalsString = (
  raw: string,
  decimals: number,
  integerOnly = false,
): string => {
  if (raw === "") return raw;
  const n = Number(raw);
  if (!Number.isFinite(n)) return raw;
  return integerOnly ? String(Math.trunc(n)) : n.toFixed(Math.max(0, decimals));
};

export const truncateMiddle = (text: string, maxLength: number): string => {
  if (text.length <= maxLength) return text;
  const keep = maxLength - 1;
  const left = Math.ceil(keep / 2);
  const right = Math.floor(keep / 2);
  return `${text.slice(0, left)}…${text.slice(-right)}`;
};

export const formatNumberInK = (value: number, precision = 1): string => {
  const ranges = [
    { threshold: 1000000000000, suffix: "T", divider: 1000000000000 },
    { threshold: 1000000000, suffix: "B", divider: 1000000000 },
    { threshold: 1000000, suffix: "M", divider: 1000000 },
    { threshold: 1000, suffix: "K", divider: 1000 },
  ];

  const formatValue = (num: number): string =>
    isInteger(num) ? num.toString() : num.toFixed(precision);

  const range = ranges.find((r) => value >= r.threshold);

  return range
    ? `${formatValue(value / range.divider)}${range.suffix}`
    : isNumber(value)
      ? formatValue(value)
      : String(value);
};

export const calculatePercentageChange = (
  baseValue: number | null | undefined,
  newValue: number | null | undefined,
): number | undefined => {
  if (!isNumber(baseValue) || !isNumber(newValue)) return undefined;
  if (baseValue === 0 && newValue === 0) return 0;
  if (baseValue === 0) return undefined;
  return ((newValue - baseValue) / Math.abs(baseValue)) * 100;
};

export const updateTextAreaHeight = (
  textarea: HTMLTextAreaElement | null,
  minHeight: number = 80,
) => {
  if (!textarea) return;

  const BORDER_WIDTH = 1;

  textarea.style.height = `${minHeight}px`;
  const scrollHeight = textarea.scrollHeight + BORDER_WIDTH * 2;

  textarea.style.height = scrollHeight + "px";
};

export const capitalizeFirstLetter = (str?: string | null) =>
  str ? str.charAt(0).toUpperCase() + str.slice(1) : "";

export const isMac =
  typeof navigator !== "undefined" &&
  navigator.platform.toUpperCase().includes("MAC");

export const modifierKey = isMac ? "meta" : "ctrl";

export const stripColumnPrefix = (column: string, prefix: string): string => {
  const prefixWithDot = `${prefix}.`;
  return column.startsWith(prefixWithDot)
    ? column.slice(prefixWithDot.length)
    : column;
};

export const removeUndefinedKeys = <T>(value: T): T => {
  if (value === null || value === undefined) {
    return value;
  }

  if (isArray(value)) {
    return value.map((item) => removeUndefinedKeys(item)) as T;
  }

  if (isPlainObject(value)) {
    return mapValues(
      pickBy(value as Record<string, unknown>, (v) => v !== undefined),
      (v) => removeUndefinedKeys(v),
    ) as T;
  }

  return value;
};

// lodash, not fast-deep-equal, which calls a key named "valueOf" or "toString" as a method.
export const isLooseEqual = <T>(a: T, b: T): boolean => {
  return isEqual(removeUndefinedKeys(a), removeUndefinedKeys(b));
};

export const generateBatchGroupId = (): string => uuidv4();

export const escapeJsString = (value: string): string => {
  return value.replace(/["\\\n\r\t]/g, (ch) => {
    switch (ch) {
      case "\\":
        return "\\\\";
      case '"':
        return '\\"';
      case "\n":
        return "\\n";
      case "\r":
        return "\\r";
      case "\t":
        return "\\t";
      default:
        return ch;
    }
  });
};

export const getSelectAllCheckedState = (
  selectedCount: number,
  totalCount: number,
): boolean | "indeterminate" => {
  if (totalCount === 0) return false;
  if (selectedCount >= totalCount) return true;
  if (selectedCount > 0) return "indeterminate";
  return false;
};
