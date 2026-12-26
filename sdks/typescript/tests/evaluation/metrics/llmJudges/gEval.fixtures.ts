interface LogprobEntry {
  token: string;
  logprob: number;
  top_logprobs?: Array<{ token: string; logprob: number }>;
}

// A provider response with logprobs, as the Vercel AI SDK returns it for OpenAI.
const openAIResponse = (text: string, entries: LogprobEntry[]) => ({
  text,
  providerMetadata: { openai: { logprobs: [entries] } },
});

// A response whose score token (position 3) carries the given top_logprobs.
export const openAILogprobResponse = (
  text: string,
  scoreToken: string,
  candidates: ReadonlyArray<readonly [string, number]>
) =>
  openAIResponse(text, [
    { token: '{"', logprob: -0.01 },
    { token: "score", logprob: -0.01 },
    { token: '":', logprob: -0.01 },
    {
      token: scoreToken,
      logprob: candidates[0][1],
      top_logprobs: candidates.map(([token, logprob]) => ({ token, logprob })),
    },
  ]);

type TokenWithCandidates = readonly [
  token: string,
  candidates: ReadonlyArray<readonly [token: string, probability: number]>,
];

// A response built from its whole token stream, so the score can sit at any
// position. A plain string is a token without candidates.
export const openAITokenStreamResponse = (
  tokens: ReadonlyArray<string | TokenWithCandidates>
) => {
  const entries = tokens.map((entry) => {
    const [token, candidates] = typeof entry === "string" ? [entry, []] : entry;
    return {
      token,
      logprob: -0.01,
      top_logprobs: candidates.map(([candidate, probability]) => ({
        token: candidate,
        logprob: Math.log(probability),
      })),
    };
  });

  return openAIResponse(entries.map(({ token }) => token).join(""), entries);
};
