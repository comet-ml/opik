# Real API Integration Tests

## Running Tests Locally

1. **Create `.env` file** in `sdks/typescript` with your API key:

```bash
OPIK_API_KEY=your_real_api_key_here
```

2. **Run tests**:

```bash
npm run test:integration
```

Tests automatically run when a real API key is detected.

## LLM calls

Tests that call an LLM replay recordings (`tests/integration/llmReplay/cassettes`) with or without a key. A request with no recording goes to the provider when its key is set, and fails the run when it is not. The one test that needs the real provider (OpenAI's log-probabilities) runs when `OPENAI_API_KEY` is set and skips otherwise. `OPIK_TEST_LLM_RECORD=missing` records the requests that have none. See "Integration Tests" in `design/TESTING.md`.
