import { describe, it, expect } from "vitest";
import {
  checkLogprobScore,
  parseModelOutputString,
  parseProviderResponse,
} from "@/evaluation/metrics/llmJudges/gEval/parser";
import { MetricComputationError } from "@/evaluation/metrics/errors";
import {
  openAILogprobResponse,
  openAITokenStreamResponse,
} from "./gEval.fixtures";

describe("GEval Parser", () => {
  const metricName = "g_eval_metric";

  describe("parseModelOutputString", () => {
    describe("Valid JSON parsing", () => {
      it("should parse score 0 and normalize to 0.0", () => {
        const input = JSON.stringify({ score: 0, reason: "Poor quality" });
        const result = parseModelOutputString(input, metricName);

        expect(result.name).toBe(metricName);
        expect(result.value).toBe(0.0);
        expect(result.reason).toBe("Poor quality");
      });

      it("should parse score 10 and normalize to 1.0", () => {
        const input = JSON.stringify({ score: 10, reason: "Excellent" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBe(1.0);
        expect(result.reason).toBe("Excellent");
      });

      it("should parse score 5 and normalize to 0.5", () => {
        const input = JSON.stringify({ score: 5, reason: "Average" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBe(0.5);
      });

      it("should parse score 7 and normalize to 0.7", () => {
        const input = JSON.stringify({ score: 7, reason: "Good" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.7);
      });

      it("should handle decimal scores within 0-10 range", () => {
        const input = JSON.stringify({ score: 3.5, reason: "Below average" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.35);
      });
    });

    describe("JSON extraction from wrapped content", () => {
      it("should extract JSON from text with prefix", () => {
        const input =
          'Analysis: {"score": 8, "reason": "High quality output"}';
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.8);
        expect(result.reason).toBe("High quality output");
      });

      it("should extract JSON from text with suffix", () => {
        const input = '{"score": 3, "reason": "Below average"} - Complete.';
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.3);
      });
    });

    describe("Error handling - Invalid scores", () => {
      it("should throw for score greater than 10", () => {
        const input = JSON.stringify({ score: 11, reason: "Invalid" });

        expect(() => parseModelOutputString(input, metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw for negative score", () => {
        const input = JSON.stringify({ score: -1, reason: "Invalid" });

        expect(() => parseModelOutputString(input, metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw for non-numeric score", () => {
        const input = JSON.stringify({ score: "high", reason: "Invalid" });

        expect(() => parseModelOutputString(input, metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw for missing score", () => {
        const input = JSON.stringify({ reason: "No score" });

        expect(() => parseModelOutputString(input, metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw for null score", () => {
        const input = JSON.stringify({ score: null, reason: "Null" });

        expect(() => parseModelOutputString(input, metricName)).toThrow(
          MetricComputationError
        );
      });
    });

    describe("Error handling - Invalid JSON", () => {
      it("should throw for non-JSON content", () => {
        expect(() =>
          parseModelOutputString("Not JSON", metricName)
        ).toThrow(MetricComputationError);
      });

      it("should throw for empty string", () => {
        expect(() => parseModelOutputString("", metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw for malformed JSON", () => {
        expect(() =>
          parseModelOutputString('{"score": 5, "reason":', metricName)
        ).toThrow(MetricComputationError);
      });
    });

    describe("Reason handling", () => {
      it("should handle missing reason as empty string", () => {
        const input = JSON.stringify({ score: 5 });
        const result = parseModelOutputString(input, metricName);

        expect(result.reason).toBe("");
      });

      it("should convert non-string reason to string", () => {
        const input = JSON.stringify({ score: 5, reason: 123 });
        const result = parseModelOutputString(input, metricName);

        expect(result.reason).toBe("123");
      });
    });

    describe("Wrong key name", () => {
      it("should throw when score key is named differently", () => {
        const input = JSON.stringify({
          g_eval_score: 1.8,
          reason: "Score exceeds valid range.",
        });

        expect(() => parseModelOutputString(input, metricName)).toThrow(
          MetricComputationError
        );
      });
    });

    describe("Boundary scores", () => {
      it("should parse float score 10.0 and normalize to 1.0", () => {
        const input = JSON.stringify({ score: 10.0, reason: "Perfect" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBe(1.0);
      });

      it("should parse float score 0.0 and normalize to 0.0", () => {
        const input = JSON.stringify({ score: 0.0, reason: "Terrible" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBe(0.0);
      });

      it("should parse score 1 and normalize to 0.1", () => {
        const input = JSON.stringify({ score: 1, reason: "Very low" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.1);
      });

      it("should parse score 9 and normalize to 0.9", () => {
        const input = JSON.stringify({ score: 9, reason: "Very high" });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.9);
      });
    });

    describe("Extra fields", () => {
      it("should ignore extra fields in JSON", () => {
        const input = JSON.stringify({
          score: 7,
          reason: "Good",
          confidence: 0.95,
          extra: "data",
        });
        const result = parseModelOutputString(input, metricName);

        expect(result.value).toBeCloseTo(0.7);
        expect(result.reason).toBe("Good");
      });
    });

    describe("Custom metric names", () => {
      it("should use provided metric name", () => {
        const input = JSON.stringify({ score: 5, reason: "Test" });
        const result = parseModelOutputString(input, "custom_name");

        expect(result.name).toBe("custom_name");
      });
    });
  });

  describe("parseProviderResponse", () => {
    describe("Logprobs weighted averaging", () => {
      it("should compute weighted average from logprobs", () => {
        const response = {
          text: JSON.stringify({ score: 7, reason: "Good quality" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "7",
                    logprob: -0.5,
                    top_logprobs: [
                      { token: "7", logprob: -0.5 },
                      { token: "8", logprob: -1.0 },
                      { token: "6", logprob: -2.0 },
                    ],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.name).toBe(metricName);
        expect(result.value).toBeGreaterThan(0);
        expect(result.value).toBeLessThanOrEqual(1);
        expect(result.reason).toBe("Good quality");
      });

      it("should handle single logprob entry", () => {
        const response = {
          text: JSON.stringify({ score: 9, reason: "Excellent" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "9",
                    logprob: -0.1,
                    top_logprobs: [{ token: "9", logprob: -0.1 }],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.9, 1);
      });

      it("should ignore non-decimal tokens in logprobs", () => {
        const response = {
          text: JSON.stringify({ score: 5, reason: "Average" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "5",
                    logprob: -0.3,
                    top_logprobs: [
                      { token: "5", logprob: -0.3 },
                      { token: "abc", logprob: -1.0 },
                      { token: ".", logprob: -2.0 },
                    ],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.5, 1);
      });

      it("should ignore tokens with score > 10", () => {
        const response = {
          text: JSON.stringify({ score: 8, reason: "Good" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "8",
                    logprob: -0.3,
                    top_logprobs: [
                      { token: "8", logprob: -0.3 },
                      { token: "15", logprob: -1.0 },
                    ],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.8, 1);
      });
    });

    describe("Fallback to text parsing", () => {
      it("should fall back when no providerMetadata", () => {
        const response = {
          text: JSON.stringify({ score: 6, reason: "Decent" }),
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.6);
        expect(result.reason).toBe("Decent");
      });

      it("should fall back when logprobs content is too short", () => {
        const response = {
          text: JSON.stringify({ score: 4, reason: "Below average" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.4);
      });

      it("should fall back when logprobs is null", () => {
        const response = {
          text: JSON.stringify({ score: 3, reason: "Low" }),
          providerMetadata: {
            openai: {
              logprobs: null,
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.3);
      });

      it("should use token candidate when no valid logprobs", () => {
        const response = {
          text: JSON.stringify({ score: 7, reason: "Good" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "7",
                    logprob: -0.3,
                    top_logprobs: [{ token: "abc", logprob: -0.3 }],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.7);
      });
    });

    describe("Error handling", () => {
      it("should throw when response has no text", () => {
        const response = {};

        expect(() => parseProviderResponse(response, metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw when response is null", () => {
        expect(() => parseProviderResponse(null, metricName)).toThrow(
          MetricComputationError
        );
      });

      it("should throw when token candidate is non-decimal and no valid logprobs", () => {
        const response = {
          text: JSON.stringify({ score: 7, reason: "Good" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "abc",
                    logprob: -0.3,
                    top_logprobs: [{ token: "xyz", logprob: -0.3 }],
                  },
                ],
              ],
            },
          },
        };

        expect(() => parseProviderResponse(response, metricName)).toThrow(
          MetricComputationError
        );
      });
    });

    describe("Logprobs edge cases", () => {
      it("should handle logprob value of 0.0 (probability 1.0)", () => {
        const response = {
          text: JSON.stringify({ score: 10, reason: "Perfect" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "10",
                    logprob: 0.0,
                    top_logprobs: [{ token: "10", logprob: 0.0 }],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(1.0);
      });

      it("should handle empty top_logprobs array and use token candidate", () => {
        const response = {
          text: JSON.stringify({ score: 4, reason: "Below average" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "4",
                    logprob: -0.5,
                    top_logprobs: [],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.4);
      });

      it("should skip logprob entries with null logprob values", () => {
        const response = {
          text: JSON.stringify({ score: 6, reason: "Decent" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "6",
                    logprob: -0.3,
                    top_logprobs: [
                      { token: "6", logprob: null },
                      { token: "7", logprob: -1.0 },
                    ],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.7, 1);
      });

      it("should handle score token '0' in logprobs correctly", () => {
        const response = {
          text: JSON.stringify({ score: 0, reason: "Very poor" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "0",
                    logprob: -0.1,
                    top_logprobs: [
                      { token: "0", logprob: -0.1 },
                      { token: "1", logprob: -3.0 },
                    ],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeGreaterThanOrEqual(0);
        expect(result.value).toBeLessThan(0.1);
      });

      it("should handle missing top_logprobs field and use token candidate", () => {
        const response = {
          text: JSON.stringify({ score: 3, reason: "Low" }),
          providerMetadata: {
            openai: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "3",
                    logprob: -0.5,
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.3);
      });
    });

    describe("Off-scale replies", () => {
      // Each reply is off the 0-10 scale, but some of its candidates are on
      // it. Before the text score was checked, the off-scale candidates were
      // skipped and the rest averaged into a plausible score (shown per case).
      it.each([
        {
          // (0.06 * 10 + 0.04 * 9) / (0.06 + 0.04) / 10 = 0.96
          score: 15,
          candidates: [
            ["15", Math.log(0.9)],
            ["10", Math.log(0.06)],
            ["9", Math.log(0.04)],
          ] as Array<[string, number]>,
        },
        {
          // 0.1 * 10 / 0.1 / 10 = 1.0
          score: 100,
          candidates: [
            ["100", Math.log(0.9)],
            ["10", Math.log(0.1)],
          ] as Array<[string, number]>,
        },
        {
          // 0.1 * 1 / 0.1 / 10 = 0.1
          score: 11,
          candidates: [
            ["11", Math.log(0.9)],
            ["1", Math.log(0.1)],
          ] as Array<[string, number]>,
        },
      ])("should reject a reply of $score", ({ score, candidates }) => {
        const text = JSON.stringify({ score, reason: "Off scale" });
        const response = openAILogprobResponse(text, String(score), candidates);

        expect(() => parseModelOutputString(text, metricName)).toThrow(
          MetricComputationError
        );
        expect(() => parseProviderResponse(response, metricName)).toThrow(
          MetricComputationError
        );
      });
    });

    describe("Weighted score", () => {
      it("should weight the candidates rather than return the text score", () => {
        // (0.6 * 7 + 0.3 * 8 + 0.1 * 6) / (0.6 + 0.3 + 0.1) / 10 = 0.72
        const response = openAILogprobResponse(
          JSON.stringify({ score: 7, reason: "Good" }),
          "7",
          [
            ["7", Math.log(0.6)],
            ["8", Math.log(0.3)],
            ["6", Math.log(0.1)],
          ]
        );

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.72, 12);
        expect(result.reason).toBe("Good");
      });

      it("should score 1.0 when all the mass is on 10, whatever the logprob", () => {
        // Expected: 10 * p / p / 10 = 1.0 for every p. In floats the division
        // can land a hair above or below 1.0; above must not raise.
        const failures: string[] = [];
        for (let step = 1; step <= 2000; step++) {
          const logprob = -step / 1000;
          const response = openAILogprobResponse(
            JSON.stringify({ score: 10, reason: "Perfect" }),
            "10",
            [["10", logprob]]
          );
          try {
            const { value } = parseProviderResponse(response, metricName);
            if (!(value <= 1.0 && Math.abs(value - 1.0) <= 1e-15)) {
              failures.push(`${logprob}: ${value}`);
            }
          } catch (error) {
            failures.push(`${logprob}: ${(error as Error).message}`);
          }
        }

        expect(failures).toEqual([]);
      });

      // NaN and Infinity cannot come from JSON, but a provider object built
      // in code can carry them. 1000 overflows Math.exp; exp(709) is finite,
      // but times 10 it overflows the weighted sum.
      it.each([
        ["NaN", NaN],
        ["Infinity", Infinity],
        ["1000", 1000],
        ["709", 709],
      ])("should blame the logprobs for a logprob of %s", (_label, logprob) => {
        const response = openAILogprobResponse(
          JSON.stringify({ score: 10, reason: "Perfect" }),
          "10",
          [["10", logprob]]
        );

        let thrown: unknown;
        try {
          parseProviderResponse(response, metricName);
        } catch (error) {
          thrown = error;
        }

        expect(thrown).toBeInstanceOf(MetricComputationError);
        expect((thrown as MetricComputationError).cause?.message).toMatch(
          /logprobs are not finite or overflow: 10: /
        );
      });

      it("should use the token candidate when every logprob is -Infinity", () => {
        // exp(-Infinity) is 0, so no candidate carries any probability mass:
        // the same fallback as when no candidate is a digit.
        const response = openAILogprobResponse(
          JSON.stringify({ score: 8, reason: "Good" }),
          "8",
          [
            ["8", -Infinity],
            ["9", -Infinity],
          ]
        );

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBe(0.8);
      });
    });

    describe("Score token position", () => {
      const eightOrSeven = [
        ["8", 0.9],
        ["7", 0.1],
      ] as const;
      const misleadingDigit = ["3", [["3", 1]]] as const;

      it.each([
        {
          layout: "a space in its own token before the digit",
          tokens: ['{"', "score", '":', " ", ["8", eightOrSeven], "}"],
        },
        {
          layout: "the space folded into the score token",
          tokens: [
            '{"',
            "score",
            '":',
            [
              " 8",
              [
                [" 8", 0.9],
                [" 7", 0.1],
              ],
            ],
            "}",
          ],
        },
        {
          layout: "the reason first, with a digit at the old fixed position",
          tokens: [
            '{"',
            "reason",
            '":"',
            misleadingDigit,
            ' facts wrong","',
            "score",
            '":',
            ["8", eightOrSeven],
            "}",
          ],
        },
        {
          layout: "a code fence around the JSON",
          tokens: [
            "```",
            "json",
            "\n",
            '{"',
            "score",
            '":',
            ["8", eightOrSeven],
            "}\n```",
          ],
        },
        {
          layout: "a nested score before the top-level one",
          tokens: [
            '{"details":{"',
            "score",
            '":',
            misleadingDigit,
            '},"score":',
            ["8", eightOrSeven],
            "}",
          ],
        },
        {
          layout: "a nested score after the top-level one",
          tokens: [
            '{"',
            "score",
            '":',
            ["8", eightOrSeven],
            ',"details":{"score":',
            misleadingDigit,
            "}}",
          ],
        },
        {
          layout: "a score and braces quoted inside the reason",
          tokens: [
            '{"reason":"',
            '} {\\"score\\":',
            misleadingDigit,
            '","score":',
            ["8", eightOrSeven],
            "}",
          ],
        },
        {
          layout: "a repeated score key, where the last one counts",
          tokens: [
            '{"',
            "score",
            '":',
            misleadingDigit,
            ',"score":',
            ["8", eightOrSeven],
            "}",
          ],
        },
        {
          layout: "an empty token before the digit",
          tokens: ['{"', "score", '":', "", ["8", eightOrSeven], "}"],
        },
      ] as const)("should weight the score token with $layout", ({ tokens }) => {
        const result = parseProviderResponse(
          openAITokenStreamResponse(tokens),
          metricName
        );

        expect(result.value).toBeCloseTo(0.79, 10);
      });

      it("should read a 10 split over two tokens as 10", () => {
        const response = openAITokenStreamResponse([
          '{"',
          "score",
          '":',
          [
            "1",
            [
              ["1", 0.99],
              ["9", 0.01],
            ],
          ],
          ["0", [["0", 1]]],
          "}",
        ]);

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBe(1);
      });

      it("should count a single-token 10 among the candidates of a split 10", () => {
        const response = openAITokenStreamResponse([
          '{"',
          "score",
          '":',
          [
            "1",
            [
              ["1", 0.5],
              ["10", 0.3],
              ["0", 0.2],
            ],
          ],
          [
            "0",
            [
              ["0", 0.9],
              ["5", 0.1],
            ],
          ],
          "}",
        ]);

        const result = parseProviderResponse(response, metricName);

        // "10": 0.5 * 0.9 + 0.3, "00": 0.2 * 0.9, "05": 0.2 * 0.1.
        // "15" and the three-digit combinations are off the 0-10 scale.
        const expected = (10 * 0.75 + 5 * 0.02) / (0.75 + 0.18 + 0.02) / 10;
        expect(result.value).toBeCloseTo(expected, 10);
      });

      it("should use the text score when the score token also carries punctuation", () => {
        const response = openAITokenStreamResponse([
          '{"reason":"',
          "r",
          '","',
          "score",
          ['":8}', [['":8}', 1]]],
        ]);

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBe(0.8);
        expect(result.reason).toBe("r");
      });

      it("should use the text score when the score is not a whole number", () => {
        const response = openAITokenStreamResponse([
          '{"',
          "score",
          '":',
          ["3", [["3", 1]]],
          ".",
          ["5", [["5", 1]]],
          "}",
        ]);

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBe(0.35);
      });

      it("should keep the fixed position when the tokens do not contain the key", () => {
        const response = {
          ...openAITokenStreamResponse(["a", "b", "c", ["8", eightOrSeven]]),
          text: JSON.stringify({ score: 8, reason: "Good" }),
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.79, 10);
      });
    });

    describe("checkLogprobScore", () => {
      it("should set a rounding overshoot above 1.0 to 1.0", () => {
        expect(checkLogprobScore(1.0000000000000002)).toBe(1.0);
        expect(checkLogprobScore(1.0 + 1e-9)).toBe(1.0);
      });

      it("should keep in-range scores as they are", () => {
        expect(checkLogprobScore(0.0)).toBe(0.0);
        expect(checkLogprobScore(0.72)).toBe(0.72);
        expect(checkLogprobScore(0.9999999999999998)).toBe(0.9999999999999998);
        expect(checkLogprobScore(1.0)).toBe(1.0);
      });

      // No reply reaches these: candidates are limited to 0-10 before the
      // weighting. They show the tolerance is narrow.
      it.each([
        ["a weighted mean of 10.5", 1.05],
        ["just past the tolerance", 1.0 + 2e-9],
        ["a negative score", -0.1],
        ["NaN", NaN],
      ])("should throw on %s", (_label, score) => {
        expect(() => checkLogprobScore(score)).toThrow(/out of \[0, 1\] range/);
      });
    });

    describe("Provider detection", () => {
      it("should work with any provider key in providerMetadata", () => {
        const response = {
          text: JSON.stringify({ score: 5, reason: "Average" }),
          providerMetadata: {
            anthropic: {
              logprobs: [
                [
                  { token: '{"', logprob: -0.01 },
                  { token: "score", logprob: -0.01 },
                  { token: '":', logprob: -0.01 },
                  {
                    token: "5",
                    logprob: -0.1,
                    top_logprobs: [{ token: "5", logprob: -0.1 }],
                  },
                ],
              ],
            },
          },
        };

        const result = parseProviderResponse(response, metricName);

        expect(result.value).toBeCloseTo(0.5, 1);
      });
    });
  });
});
