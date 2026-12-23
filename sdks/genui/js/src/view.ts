export type Area = "widget";
export const AREAS: readonly Area[] = ["widget"];

export interface QueryInput {
  kind: "query";
  query_id: string;
  columns?: Record<string, string>;
}

export type ViewInput = QueryInput;
export type ViewInputs = Record<string, ViewInput>;
export const INPUT_KINDS: readonly string[] = ["query"];

export type Library = "vega" | "table";
export const LIBRARIES: readonly Library[] = ["vega", "table"];

export interface View {
  type: "html";
  engine_version: number;
  html: string;
  inputs: ViewInputs;
  libraries?: readonly Library[];
}

export type ViewData = Record<string, unknown>;

export const MAX_HTML_LENGTH = 1_000_000;
export const RECOMMENDED_HTML_KB = 20;
export const MAX_FRAME_HEIGHT = 1200;

export const MAX_VIEW_STATE_LENGTH = 8_192;
export const MAX_VIEW_STATE_KEYS = 32;
export const MAX_VIEW_STATE_KEY_LENGTH = 64;
export const VIEW_STATE_MIN_INTERVAL_MS = 500;

export type ViewState = Record<string, unknown>;

export interface ViewStateApi {
  get: (key: string) => unknown;
  set: (key: string, value: unknown) => void;
  subscribe: (fn: () => void) => () => void;
}

export const sanitizeViewState = (value: unknown): ViewState | null => {
  let text: string | undefined;
  let parsed: unknown;
  try {
    text = JSON.stringify(value);
    if (text === undefined) return null;
    parsed = JSON.parse(text);
  } catch {
    return null;
  }
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed))
    return null;
  const keys = Object.keys(parsed);
  if (
    keys.length > MAX_VIEW_STATE_KEYS ||
    keys.some((key) => key.length > MAX_VIEW_STATE_KEY_LENGTH) ||
    text.length > MAX_VIEW_STATE_LENGTH
  )
    return null;
  return parsed as ViewState;
};

export const SUMMARY_MAX_LENGTH = 120;
