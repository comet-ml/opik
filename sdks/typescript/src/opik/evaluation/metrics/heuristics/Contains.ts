import { z } from "zod";
import { EvaluationScoreResult } from "../../types";
import { BaseMetric } from "../BaseMetric";
import { caseFold, normalizeText } from "./textNormalization";

const INVALID_SUBSTRING = "substring must be a non-empty string";

const validationSchema = z.object({
  output: z.string(),
  substring: z.string(),
});
type Input = z.infer<typeof validationSchema>;

/**
 * Contains metric - checks if the actual output contains the substring string.
 * Simple metric for substring matching.
 */
export class Contains extends BaseMetric {
  private caseSensitive: boolean;

  /**
   * Creates a new Contains metric
   * @param name Optional name for the metric (defaults to "contains")
   * @param trackMetric Whether to track the metric
   * @param caseSensitive Whether the match should be case-sensitive (defaults to false).
   *   Case-insensitive matching uses Unicode case folding, so "STRASSE" matches "straße".
   *   Text is NFC-normalized in both modes, so a precomposed and a decomposed "é" match.
   */
  constructor(name = "contains", trackMetric = true, caseSensitive = false) {
    super(name, trackMetric);
    this.caseSensitive = caseSensitive;
  }

  public validationSchema = validationSchema;

  /**
   * Calculates a score based on whether output contains substring
   * @param input Actual output to evaluate, must include `output` and `substring` properties
   * @returns Score result (1.0 if found, 0.0 if not found)
   * @throws {TypeError} If the substring is not a non-empty string
   */
  async score(input: Input): Promise<EvaluationScoreResult> {
    const { output, substring } = input;
    // Check the value here so evaluation reports a scoring error for an empty substring.
    if (typeof substring !== "string" || substring.length === 0) {
      throw new TypeError(INVALID_SUBSTRING);
    }

    // NFC only adds matches: a substring that starts inside a combining
    // sequence (e.g. "́b" in "áb") disappears once the output is
    // composed, so the un-normalized text is checked as well.
    const rawOutput = this.caseSensitive ? output : caseFold(output);
    const rawSubstring = this.caseSensitive ? substring : caseFold(substring);
    const contains =
      normalizeText(output, this.caseSensitive).includes(
        normalizeText(substring, this.caseSensitive),
      ) || rawOutput.includes(rawSubstring);

    if (contains) {
      return {
        name: this.name,
        value: 1.0,
        reason: `Contains: "${substring}" found in output.`,
      };
    }

    return {
      name: this.name,
      value: 0.0,
      reason: `Contains: "${substring}" not found in output.`,
    };
  }
}
