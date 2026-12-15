# LLM recordings

One file per distinct LLM request the integration suite makes, replayed in
replay mode, the default. See "LLM calls" in `design/TESTING.md` for how they
are used and re-recorded.

The recordings here were not made against OpenAI or Anthropic. Their answers
come from `claude -p` through `../claudeUpstream.mjs`, and the provider envelope
around each answer is synthetic: an `openai` file says so in
`response.body.metadata.recorded_from`, an `anthropic` file in the id of its
message. They pin the request the SDK builds and give the tests an answer to
work with, and say nothing about a provider's wire format or model: the live run
on `main` covers that, and the log-probabilities test calls OpenAI on pull
requests. Recording with `OPENAI_API_KEY` and `ANTHROPIC_API_KEY` set replaces
them with real ones.
