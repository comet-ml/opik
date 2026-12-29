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
