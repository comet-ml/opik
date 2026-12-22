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

const SCORE_TOKEN_POSITION = 3;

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

    if (!entries || entries.length <= SCORE_TOKEN_POSITION) {
      logger.debug("No logprobs found, falling back to text-based parsing");
      return textResult;
    }

    const entry = entries[SCORE_TOKEN_POSITION];
    const topLogprobs = entry.top_logprobs ?? [];
    const tokenCandidate = String(entry.token ?? "");

    let linearProbsSum = 0.0;
    let weightedScoreSum = 0.0;

    for (const candidate of topLogprobs) {
      const tokenStr = String(candidate.token ?? "");
      if (!/^\d+$/.test(tokenStr)) continue;

      const score = parseInt(tokenStr, 10);
      if (score < 0 || score > 10) continue;

      if (candidate.logprob == null) continue;

      const linearProb = Math.exp(candidate.logprob);
      linearProbsSum += linearProb;
      weightedScoreSum += linearProb * score;
    }

    // A logprob of Infinity or NaN, or one large enough for Math.exp to
    // overflow, makes the weighted mean NaN or Infinity. Name the logprobs
    // here rather than let the [0, 1] range check blame the score.
    if (
      !Number.isFinite(linearProbsSum) ||
      !Number.isFinite(weightedScoreSum)
    ) {
      const candidates = topLogprobs
        .map((candidate) => `${candidate.token}: ${candidate.logprob}`)
        .join(", ");
      throw new Error(
        `Failed to compute final score from log_probs, the score token's logprobs are not finite or overflow: ${candidates}`
      );
    }

    let finalScore: number;

    if (linearProbsSum !== 0.0) {
      finalScore = weightedScoreSum / linearProbsSum / 10;
    } else {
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
