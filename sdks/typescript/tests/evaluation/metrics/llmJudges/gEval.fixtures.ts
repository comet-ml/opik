// A provider response whose score token (position 3) carries the given
// top_logprobs, as the Vercel AI SDK returns it for OpenAI.
export const openAILogprobResponse = (
  text: string,
  scoreToken: string,
  candidates: ReadonlyArray<readonly [string, number]>
) => ({
  text,
  providerMetadata: {
    openai: {
      logprobs: [
        [
          { token: '{"', logprob: -0.01 },
          { token: "score", logprob: -0.01 },
          { token: '":', logprob: -0.01 },
          {
            token: scoreToken,
            logprob: candidates[0][1],
            top_logprobs: candidates.map(([token, logprob]) => ({
              token,
              logprob
            }))
          }
        ]
      ]
    }
  }
});

type TokenWithCandidates = readonly [
  token: string,
  candidates: ReadonlyArray<readonly [token: string, probability: number]>
];

// A provider response built from its whole token stream, so the score can sit
// at any position. A plain string is a token without candidates.
export const openAITokenStreamResponse = (
  tokens: ReadonlyArray<string | TokenWithCandidates>
) => ({
  text: tokens
    .map((token) => (typeof token === "string" ? token : token[0]))
    .join(""),
  providerMetadata: {
    openai: {
      logprobs: [
        tokens.map((entry) => {
          const [token, candidates] =
            typeof entry === "string" ? [entry, []] : entry;
          return {
            token,
            logprob: -0.01,
            top_logprobs: candidates.map(([candidate, probability]) => ({
              token: candidate,
              logprob: Math.log(probability)
            }))
          };
        })
      ]
    }
  }
});
