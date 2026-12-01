import type { ModelPriceProblem, ModelPriceProblems } from "./types";

export type ModelPricesSaveError =
  | { kind: "forbidden" }
  | { kind: "conflict" }
  | { kind: "invalid"; problems: ModelPriceProblems }
  | { kind: "disabled" }
  | { kind: "unknown"; message?: string };

type JsonObject = Record<string, unknown>;

const isObject = (value: unknown): value is JsonObject =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const isProblem = (value: unknown): value is ModelPriceProblem =>
  isObject(value) &&
  typeof value.code === "string" &&
  typeof value.message === "string";

const problemsOf = (body: unknown): ModelPriceProblems | undefined => {
  if (!isObject(body) || !Array.isArray(body.errors)) {
    return undefined;
  }
  const errors = body.errors.filter(isProblem);
  const warnings = Array.isArray(body.warnings)
    ? body.warnings.filter(isProblem)
    : [];
  return errors.length ? { errors, warnings } : undefined;
};

const messageOf = (body: unknown): string | undefined => {
  if (!isObject(body)) {
    return undefined;
  }
  if (typeof body.message === "string") return body.message;
  if (typeof body.msg === "string") return body.msg;
  if (Array.isArray(body.errors) && typeof body.errors[0] === "string") {
    return body.errors[0];
  }
  return undefined;
};

const CONTROL_CHARS = /\p{Cc}/gu;
// Bidi overrides like U+202E could show a server message reordered in the toast.
const FORMAT_CHARS = /\p{Cf}/gu;

const cleanMessage = (message: string | undefined) => {
  if (message === undefined) return undefined;
  const cleaned = message
    .replace(CONTROL_CHARS, " ")
    .replace(FORMAT_CHARS, "")
    .replace(/\s+/g, " ")
    .trim();
  return cleaned || undefined;
};

// Opik also answers 503 when it couldn't ask Comet about the caller's
// organization, so only this message means prices are turned off.
const PRICES_DISABLED_MESSAGE = "Custom model prices are disabled";

export const classifySaveError = (
  status: number | undefined,
  body: unknown,
): ModelPricesSaveError => {
  if (status === 403) return { kind: "forbidden" };
  if (status === 409) return { kind: "conflict" };
  if (status === 503 && messageOf(body) === PRICES_DISABLED_MESSAGE) {
    return { kind: "disabled" };
  }
  if (status === 422) {
    const problems = problemsOf(body);
    if (problems) return { kind: "invalid", problems };
  }
  return { kind: "unknown", message: cleanMessage(messageOf(body)) };
};

export const SAVE_ERROR_MESSAGES = {
  forbidden: "Only organization admins can change prices",
  conflict:
    "Someone else saved the prices while you were editing. Their version is loaded and your changes are kept on top. Review them and save again.",
  invalid: "Some rows have problems. Fix them and save again.",
  disabled: "Custom model prices are turned off on this installation",
  unknown: "The prices couldn't be saved",
};
