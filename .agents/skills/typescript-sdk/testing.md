# TypeScript SDK Testing

## Test Runner

Vitest - run with `npm test` in `sdks/typescript`

## Key Patterns

### Always Flush Before Assertions

```typescript
// Data only persists after flush
const client = new Opik();
client.trace({ name: "test" });
await client.flush();  // Required!

// Then assert
expect(mockFetch).toHaveBeenCalledWith(/* ... */);
```

### Mock Network and Timers

```typescript
import { vi } from 'vitest';

// Mock fetch for deterministic tests
vi.stubGlobal('fetch', vi.fn().mockResolvedValue(/* ... */));

// Use fake timers for batching tests
vi.useFakeTimers();
// ... do work ...
vi.advanceTimersByTime(1000);  // Trigger batch flush
```

### Control Batching in Tests

```typescript
// Option 1: Small delays
const client = new Opik({ batchDelay: 10 });

// Option 2: Advance fake timers
vi.advanceTimersByTime(1000);

// Option 3: Explicit flush
await client.flush();
```

## Integration Testing

```typescript
// Mock provider clients
const mockOpenAI = {
  chat: {
    completions: {
      create: vi.fn().mockResolvedValue({ /* response */ }),
    },
  },
};

// Assert spans recorded
expect(mockFetch).toHaveBeenCalledWith(
  expect.stringContaining('/spans'),
  expect.objectContaining({ method: 'POST' })
);
```

### LLM calls

- Integration tests that call OpenAI or Anthropic replay answers from `tests/integration/llmReplay/cassettes` through a local proxy; the SDK still makes real HTTP calls. Never mock the model for these tests.
- CI only replays: a request with no recording fails the run, and so does a recording no test uses (after a full run with no failure).
- To record: run the whole suite outside CI with the provider key set, `OPIK_TEST_LLM_PRUNE=true npm run test:integration`. It sends only the requests that have no recording, saves the answers and deletes unused files. Check the new files hold no key or personal data, and commit them with the change. Without a key, a maintainer runs the "TypeScript SDK Record LLM Answers" workflow on the branch.
- Only a test whose subject is the provider itself (e.g. token log-probabilities) calls it live: wrap its body in `liveLlm(provider, reason, ...)`; it skips without the key.
- Details: "LLM calls" in `design/TESTING.md`.

## Best Practices

- Test public API only, avoid `rest_api` internals
- Mock network to keep tests deterministic
- Assert no `ERROR` level logs unintentionally
- Always `flush()` before checking persisted data
