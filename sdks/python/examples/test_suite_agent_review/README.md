# Test suite agent review: branch notes

This branch (`test-suite-agentic-default`) adds two things to test suites:

1. **Agent trace review.** `run_tests(..., generate_assertions=True)` has the agent read each item's trace with the trace tools and report its findings as assertions. Findings sit next to the suite's own assertions, labelled `generated`.
2. **Larger tool budget for suites.** Test suite judges, including the reviewer, get 40 tool rounds per item. Online scoring keeps 10.

The scripts here exercise both with a small tool-using support agent.

## Files

- `complex_agent_suite.py`: the agent (`support_agent`, `task`) and a 5-item suite. Run it directly.
- `adversarial_suite.py`: a 20-item suite of false premises and traps, using the agent from `complex_agent_suite.py`.

## 1. Launch the branch stack locally

The stack runs on its own ports so it doesn't clash with other Opik installs. Run from `deployment/docker-compose`:

```bash
cd deployment/docker-compose
NGINX_PORT=5280 OPIK_BACKEND_PORT=8180 SERVER_ADMIN_PORT=8181 \
MYSQL_PORT=3316 REDIS_PORT=6389 CLICKHOUSE_HTTP_PORT=8223 CLICKHOUSE_NATIVE_PORT=9020 \
ZOOKEEPER_PORT=2191 MINIO_API_PORT=9011 MINIO_CONSOLE_PORT=9100 PYTHON_BACKEND_PORT=8100 \
docker compose -p opik-branch --profile opik up -d --build
```

- The UI and API are at `http://localhost:5280`. The workspace is `default`.
- The first build takes a long time. Docker needs about 8 GB. ClickHouse was killed for running out of memory once, so don't run another full Opik stack alongside this one.
- Restart a single service after a change with the same variables, for example `... docker compose -p opik-branch --profile opik up -d --build backend`.

## 2. Set up the SDK

```bash
cd sdks/python
uv pip install -e . -r tests/test_requirements.txt
```

The local Opik stack takes no API key, but the judge and the agent call OpenAI. Export the key in your shell only, and never write it to a file or commit it:

```bash
export OPENAI_API_KEY=...        # your key
export OPIK_WORKSPACE=default    # local installs only accept "default"
```

The scripts default to `OPIK_URL_OVERRIDE=http://localhost:5280/api`.

## 3. Run the example suites

```bash
cd sdks/python
.venv/bin/python examples/test_suite_agent_review/complex_agent_suite.py
.venv/bin/python examples/test_suite_agent_review/adversarial_suite.py
```

Each run prints the suite name and a pass rate, and writes a JSON report to `opik_test_suite_reports/`. Open the suite in the UI at `http://localhost:5280/default/projects/...` (the printed URL), or search for the suite name.

Expect the output to vary between runs, since the agent and the judges are language models. Last measured runs:

- Complex suite: 4 of 5 passed.
- Adversarial suite: 18 of 20 passed.

## Design

### Trace reviewer

`sdks/python/src/opik/evaluation/suite_evaluators/agentic/review.py` (`TraceReviewJudge`)

- The reviewer runs the existing agentic loop with the same trace tools (`read`, `scan`, `search`) as the agentic judge.
- It checks the run's claims and steps, and returns each finding as an assertion with `passed`, `reason`, and `confidence`.
- **Evidence rule:** the final output is not evidence for claims it makes itself. A claim passes only if something else in the trace supports it, such as a tool result, retrieved data, or the input. Unsupported claims fail.
- Findings are stored as assertion results with source `generated`. They appear in the same assertion table as user-defined assertions.
- It replaces an earlier generator that wrote assertions from the input alone. That design couldn't check behavior, and it couldn't see tools that were never called.

### Round budget

`sdks/python/src/opik/evaluation/suite_evaluators/agentic/loop.py`

- Test suites get `SUITE_MAX_TOOL_CALL_ROUNDS = 40`. Online scoring keeps `MAX_TOOL_CALL_ROUNDS = 10`.
- Each round the model is told how much budget is left.
- The judge used to hit the 10-round limit and be forced to wrap up. In the measured run, judges used 0 to 2 rounds.

### Source labels and storage

- `ScoreSource` gets a `GENERATED` value. Migration `000154_add_generated_assertion_source.sql` extends the ClickHouse `source` enum.
- Assertion JSON on experiment items includes `source`. Four SQL queries build that JSON, and each must stay in sync with the others.
- The UI shows a "Generated" badge on those assertions.

### Known gaps

- **Backend Java tests haven't been run.** They should cover the aggregates query.
- **Migration 000154's rollback is untested.** It deletes `generated` rows before shrinking the enum.
- **The judge can pass wrong answers.** In the adversarial run, it passed an answer that quoted refund amounts for a cancellation with no policy. Two items failed: one for an order-listing question the tools can't answer, and one borderline.
- **Judge model.** Verdicts vary between runs. A stronger judge model hasn't been compared yet.
- **Per-assertion verdicts.** The judge still has to report every assertion in one call. Letting it commit each verdict as it goes would support longer reviews.
- **Parameter name.** `generate_assertions` now runs the reviewer, and the name should change to something like `review_trace`.
