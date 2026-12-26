import { EvaluationScoreResult } from "@/evaluation/types";
import { MetricComputationError } from "../../errors";
import { extractJsonContentOrRaise, toJudgeScore } from "../parsingHelpers";
import { logger } from "@/utils/logger";

const GEVAL_SCORE_CALC_FAILED =
  "Failed to calculate g-eval score. The model output could not be parsed.";

export function parseModelOutputString(
  content: string,
  name: string
): EvaluationScoreResult {
  try {
    const dictContent = extractJsonContentOrRaise(content) as Record<
      string,
      unknown
    >;

    const rawScore = dictContent["score"];
    if (rawScore === null || rawScore === undefined) {
      throw new Error(`GEval score is required but got ${rawScore}`);
    }

    const scoreRaw = toJudgeScore(rawScore);

    if (isNaN(scoreRaw) || scoreRaw < 0 || scoreRaw > 10) {
      throw new Error(
        `LLM returned score outside of [0, 10] range: ${scoreRaw}`
      );
    }

    const normalisedScore = scoreRaw / 10;
    const reason = String(dictContent["reason"] ?? "");

    return {
      name,
      value: normalisedScore,
      reason,
    };
  } catch (error) {
    const errorMessage = error instanceof Error ? error.message : String(error);
    logger.error(`Failed to parse model output: ${errorMessage}`);

    throw new MetricComputationError(
      GEVAL_SCORE_CALC_FAILED,
      error instanceof Error ? error : undefined
    );
  }
}

interface LogprobEntry {
  token?: string;
  logprob?: number;
  top_logprobs?: Array<{ token?: string; logprob?: number }>;
}

function extractLogprobs(response: unknown): LogprobEntry[][] | undefined {
  if (!response || typeof response !== "object") return undefined;

  const resp = response as Record<string, unknown>;
  const providerMetadata = resp.providerMetadata as
    | Record<string, unknown>
    | undefined;
  if (!providerMetadata) return undefined;

  for (const providerKey of Object.keys(providerMetadata)) {
    const providerData = providerMetadata[providerKey] as
      | Record<string, unknown>
      | undefined;
    if (providerData && providerData.logprobs) {
      return providerData.logprobs as LogprobEntry[][];
    }
  }

  return undefined;
}

function extractTextFromResponse(response: unknown): string {
  if (!response || typeof response !== "object") {
    throw new Error("LLM response is not an object");
  }

  const resp = response as Record<string, unknown>;

  if (typeof resp.text === "string") {
    return resp.text;
  }

  throw new Error("LLM response is missing textual content");
}

// Used only when the score key cannot be found in the token stream.
const LEGACY_SCORE_TOKEN_POSITION = 3;

const SCORE_KEY_PATTERN = /"score"\s*:\s*(\d+)/y;

// A whole JSON string (an unterminated tail is tolerated) or a brace.
const JSON_STRUCTURE_PATTERN = /"(?:[^"\\]|\\[\s\S])*"?|[{}]/g;

// Returns the digits of the top-level `score` value as a [start, end) range.
// A nested `score`, or one quoted inside the reason, is not picked up. A
// repeated key resolves to the last one, as in JSON.parse.
function findTopLevelScoreRange(text: string): [number, number] | undefined {
  let range: [number, number] | undefined;
  let depth = 0;

  for (const match of text.matchAll(JSON_STRUCTURE_PATTERN)) {
    if (match[0] === "{") {
      depth += 1;
    } else if (match[0] === "}") {
      depth -= 1;
      if (depth === 0) break;
    } else if (depth === 1) {
      SCORE_KEY_PATTERN.lastIndex = match.index;
      const key = SCORE_KEY_PATTERN.exec(text);
      if (key) {
        const end = match.index + key[0].length;
        range = [end - key[1].length, end];
      }
    }
  }

  return range;
}

// The position is not fixed: tokenizers differ on where the whitespace after
// `"score":` lands, and a score of 10 can be split into two tokens.
function locateScoreEntries(
  entries: LogprobEntry[]
): LogprobEntry[] | undefined {
  const tokens = entries.map((entry) => String(entry.token ?? ""));
  const range = findTopLevelScoreRange(tokens.join(""));
  if (!range) return undefined;

  const [scoreStart, scoreEnd] = range;
  let position = 0;
  const located = entries.filter((_, index) => {
    const start = position;
    position += tokens[index].length;
    return position > start && start < scoreEnd && position > scoreStart;
  });

  return located.length === 1 || located.length === 2 ? located : undefined;
}

interface ScoreCandidate {
  digits: string;
  linearProb: number;
}

function getDigitCandidates(entry: LogprobEntry): ScoreCandidate[] {
  const candidates: ScoreCandidate[] = [];

  for (const { token, logprob } of entry.top_logprobs ?? []) {
    const digits = String(token ?? "").trim();
    if (!/^\d+$/.test(digits) || logprob == null) continue;
    candidates.push({ digits, linearProb: Math.exp(logprob) });
  }

  return candidates;
}

// For a score split over two tokens, the candidates of both are combined
// ("1" + "0"), and a first candidate that already covers the whole score ("10")
// counts on its own.
function getScoreCandidates(scoreEntries: LogprobEntry[]): ScoreCandidate[] {
  const [first, second] = scoreEntries;
  const firstCandidates = getDigitCandidates(first);
  let candidates = firstCandidates;

  if (second) {
    const scoreDigits = `${first.token ?? ""}${second.token ?? ""}`.trim();
    const secondCandidates = getDigitCandidates(second);
    candidates = firstCandidates.flatMap((a) => [
      ...(a.digits === scoreDigits ? [a] : []),
      ...secondCandidates.map((b) => ({
        digits: a.digits + b.digits,
        linearProb: a.linearProb * b.linearProb,
      })),
    ]);
  }

  return candidates.filter(({ digits }) => parseInt(digits, 10) <= 10);
}

// With all the candidate mass on 10, the weighted mean can round to just
// above 10 (10.000000000000002), so the score lands just above 1.0.
const ROUNDING_TOLERANCE = 1e-9;

export function checkLogprobScore(score: number): number {
  if (score > 1.0 && score <= 1.0 + ROUNDING_TOLERANCE) {
    return 1.0;
  }

  if (!(score >= 0.0 && score <= 1.0)) {
    throw new Error(
      `Failed to compute final score from log_probs, the value is out of [0, 1] range: ${score}`
    );
  }

  return score;
}

export function parseProviderResponse(
  response: unknown,
  name: string
): EvaluationScoreResult {
  try {
    // The text score is checked first, so a reply off the 0-10 scale is
    // rejected instead of being scored from the in-range digits that happen
    // to be among its logprob candidates.
    const text = extractTextFromResponse(response);
    const textResult = parseModelOutputString(text, name);

    const logprobs = extractLogprobs(response);
    const entries = logprobs?.[0];

    if (!entries || entries.length <= LEGACY_SCORE_TOKEN_POSITION) {
      logger.debug("No logprobs found, falling back to text-based parsing");
      return textResult;
    }

    // The candidates are whole numbers, so they cannot weight a score like 3.5.
    if (!Number.isInteger(textResult.value * 10)) {
      logger.debug(
        "GEval score is not a whole number, falling back to text-based parsing"
      );
      return textResult;
    }

    const locatedEntries = locateScoreEntries(entries);
    if (!locatedEntries) {
      logger.debug(
        "GEval score key not found in the logprob tokens, falling back to the fixed token position"
      );
    }
    const scoreEntries = locatedEntries ?? [
      entries[LEGACY_SCORE_TOKEN_POSITION],
    ];

    let linearProbsSum = 0.0;
    let weightedScoreSum = 0.0;

    for (const { digits, linearProb } of getScoreCandidates(scoreEntries)) {
      linearProbsSum += linearProb;
      weightedScoreSum += linearProb * parseInt(digits, 10);
    }

    // A logprob of Infinity or NaN, or one large enough for Math.exp to
    // overflow, makes the weighted mean NaN or Infinity. Name the logprobs
    // here rather than let the [0, 1] range check blame the score.
    if (
      !Number.isFinite(linearProbsSum) ||
      !Number.isFinite(weightedScoreSum)
    ) {
      const candidates = scoreEntries
        .flatMap((entry) => entry.top_logprobs ?? [])
        .map((candidate) => `${candidate.token}: ${candidate.logprob}`)
        .join(", ");
      throw new Error(
        `Failed to compute final score from log_probs, the score token's logprobs are not finite or overflow: ${candidates}`
      );
    }

    let finalScore: number;

    if (linearProbsSum !== 0.0) {
      finalScore = weightedScoreSum / linearProbsSum / 10;
    } else if (locatedEntries) {
      logger.debug(
        "GEval score token has no usable logprobs, falling back to text-based parsing"
      );
      return textResult;
    } else {
      const tokenCandidate = String(scoreEntries[0].token ?? "");
      if (!/^\d+$/.test(tokenCandidate)) {
        throw new MetricComputationError(GEVAL_SCORE_CALC_FAILED);
      }
      finalScore = parseInt(tokenCandidate, 10) / 10;
    }

    return {
      name,
      value: checkLogprobScore(finalScore),
      reason: textResult.reason,
    };
  } catch (error) {
    if (error instanceof MetricComputationError) throw error;

    const errorMessage = error instanceof Error ? error.message : String(error);
    logger.error(`Failed to parse model output: ${errorMessage}`);

    throw new MetricComputationError(
      GEVAL_SCORE_CALC_FAILED,
      error instanceof Error ? error : undefined
    );
  }
}
