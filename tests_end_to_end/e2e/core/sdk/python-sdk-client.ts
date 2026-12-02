/**
 * A seeded span's `usage` map: the three counts every LLM span reports, plus
 * whatever else the scenario needs.
 *
 * Open-ended because the backend's cost calculators read far more than the
 * trio — audio, cache and reasoning token counts all arrive as extra keys on
 * this same flat map (`original_usage.completion_tokens_details.reasoning_tokens`
 * and friends), and the bridge types the field as a plain `dict[str, int]`.
 *
 * Note the Python SDK normalises what it is given: a bare OTel key is re-emitted
 * under the `original_usage.` prefix. A seed that must arrive with the bare key
 * cannot go through the bridge at all — see `backendClient.createSpan`.
 */
/**
 * The value kinds `mixedScoreEvaluate`'s metric can return, as
 * `MIXED_SCORE_KINDS` in the bridge names them.
 *
 * `finite` is the control: without a score the engine must LEAVE ALONE, a
 * build that failed every score indiscriminately would satisfy every
 * assertion about the other five.
 */
export type MixedScoreKind = 'finite' | 'nan' | 'pos_inf' | 'neg_inf' | 'none' | 'long_string';

/** One score as the engine recorded it, after the non-finite rewrite. */
export interface MixedScoreResult {
  dataset_item_id: string;
  key: string;
  value_kind: MixedScoreKind | '';
  /** `0.0` for every failed score. */
  score_value: number;
  scoring_failed: boolean;
  /** The engine's replacement reason, or the metric's own for a score it kept. */
  reason: string | null;
  /**
   * `metadata.original_value` — a capped `repr()` of what the metric returned.
   *
   * `null` for an ABSENT key rather than `''`, so "the engine recorded nothing
   * here" cannot satisfy a comparison against a recorded value.
   */
  original_value: string | null;
  /** `metadata.original_reason` — the metric's own reason, moved aside. */
  original_reason: string | null;
}

export interface MixedScoreEvaluateResult {
  experiment_id: string;
  experiment_name: string;
  dataset_id: string;
  item_count: number;
  results: MixedScoreResult[];
  /** Null when every score failed and the statistics dropped the metric. */
  aggregate_mean: number | null;
  aggregate_failed_count: number | null;
  /** The values that formed the mean, so a caller can assert the denominator. */
  aggregate_values: number[];
}

export type SpanSeedUsage = {
  prompt_tokens: number;
  completion_tokens: number;
  total_tokens: number;
} & Record<string, number>;

/**
 * One dataset-item field, named by the Python type the bridge must build it as
 * before `Dataset.insert` sees it. `value` is the JSON form the object is built
 * FROM — never what it has to store as, which is the caller's assertion.
 */
/**
 * One `search_traces` / `search_spans` read's paging arguments.
 *
 * `maxBatchSize` omitted means the SDK's own default (`MAX_ENDPOINT_BATCH_SIZE`,
 * 2000) — itself a shape worth asserting, since a single-page read has to agree
 * with the many-page ones over the same population.
 */
export type StreamReadShape = {
  /** Echoed back, so a result can be matched to its shape without relying on order. */
  key: string;
  max_results: number;
  max_batch_size?: number;
};

export type TypedValueSpec = {
  kind: 'float' | 'uuid' | 'enum' | 'datetime' | 'set' | 'tuple';
  value: unknown;
};

export interface PythonSdkClient {
  createProject(args: { name: string; workspace?: string }): Promise<{ id: string; name: string }>;
  createTrace(args: {
    project_name: string;
    name: string;
    input: string;
    output: string;
    thread_id?: string;
    workspace?: string;
  }): Promise<{ id: string; name: string; project_id: string }>;
  createNestedTrace(args: {
    project_name: string;
    name: string;
    input?: Record<string, unknown>;
    output?: Record<string, unknown>;
    metadata?: Record<string, unknown>;
    tags?: string[];
    thread_id?: string;
    feedback_scores?: Array<{ name: string; value: number; reason?: string }>;
    error_info?: { exception_type: string; message: string; traceback?: string };
    duration_seconds?: number;
    /**
     * Ages the trace (and its spans) by this many days, stamping a matching
     * UUIDv7 id. Time-windowed read paths — `GET /v1/private/projects/stats`
     * above all — window on the id's embedded timestamp, so this is what puts
     * a seeded trace deterministically inside or outside a rolling window.
     */
    age_days?: number;
    spans: Array<{
      name: string;
      type?: 'general' | 'llm' | 'tool';
      input?: Record<string, unknown>;
      output?: Record<string, unknown>;
      metadata?: Record<string, unknown>;
      model?: string;
      provider?: string;
      usage?: SpanSeedUsage;
      total_cost?: number;
      parent_index?: number;
    }>;
    workspace?: string;
  }): Promise<{ id: string; name: string; project_id: string; span_count: number }>;
  createFeedbackDefinition(args: {
    name: string;
    min?: number;
    max?: number;
    workspace?: string;
  }): Promise<{ id: string; name: string }>;
  // Workspace is resolved from the bridge's env (OPIK_WORKSPACE), the same as
  // createFeedbackDefinition, so both operate on one workspace per run.
  deleteFeedbackDefinition(args: { id: string }): Promise<void>;
  createDataset(args: {
    name: string;
    project_name: string;
    description?: string;
    items?: Array<Record<string, unknown>>;
    workspace?: string;
  }): Promise<{ id: string; name: string }>;
  /**
   * One `Dataset.insert(...)` into an existing dataset — and therefore exactly
   * one new dataset version, however many 1000-item batches the SDK splits the
   * payload into. `num_threads` > 1 uploads those batches in parallel.
   * `deduplication: false` bypasses the content-hash dedup path, so identical
   * content sent twice is stored twice.
   *
   * `num_threads` is deliberately unconstrained so a caller can assert the
   * SDK's own validation of it: a value it refuses comes back as `value_error`
   * carrying the ValueError's message with `inserted: 0`, rather than as a
   * bridge failure. Validation runs before any batch is sent, so a rejected
   * insert leaves the dataset untouched.
   *
   * `enable_json_request_compression: false` selects the uncompressed upload
   * arm. Omit it to get whatever the deployment is configured for. Either way
   * `compression_enabled` reports what the upload actually did — read off the
   * client the bridge built, not echoed from this argument, so the two arms can
   * be shown to have genuinely differed.
   */
  insertDatasetItems(args: {
    dataset_name: string;
    project_name: string;
    items: Array<Record<string, unknown>>;
    num_threads?: number;
    deduplication?: boolean;
    enable_json_request_compression?: boolean;
    workspace?: string;
  }): Promise<{
    dataset_id: string;
    inserted: number;
    compression_enabled: boolean;
    value_error: string | null;
  }>;
  /**
   * Several `Dataset.insert(...)` calls sharing ONE `Dataset` object — the
   * shape `insertDatasetItems` cannot express, because the bridge builds a
   * fresh client per request and a backend-fetched `Dataset` always starts
   * with its hash cache unsynced. Reach for this only when one insert's effect
   * on the NEXT one is the subject; otherwise use `insertDatasetItems`.
   */
  insertDatasetItemsSession(args: {
    dataset_name: string;
    project_name: string;
    inserts: Array<{
      items: Array<Record<string, unknown>>;
      num_threads?: number;
      deduplication?: boolean;
    }>;
    workspace?: string;
  }): Promise<{ dataset_id: string; inserted: number[] }>;
  /**
   * One `Dataset` object driven through an insert that ABORTS part-way and then
   * a retry of the same items — opik#9393's failure path.
   *
   * Neither `insertDatasetItems` nor `insertDatasetItemsSession` can express
   * it: both feed `Dataset.insert` a list that always finishes, so the funnel
   * always completes and the stale-cache state is unreachable. Here the bridge
   * feeds the items as a generator that raises after yielding them all, keeps
   * the object, and reports the item counts it read between the steps —
   * observations the caller cannot make for itself, since the whole sequence
   * has to happen inside one request.
   */
  insertDatasetItemsRetryAfterFailedFunnel(args: {
    dataset_name: string;
    project_name: string;
    items: Array<Record<string, unknown>>;
    workspace?: string;
  }): Promise<{
    dataset_id: string;
    aborted_insert_error: string;
    items_after_aborted_insert: number;
    items_after_retry: number;
    items_after_repeat: number;
  }>;
  /**
   * One `Dataset.insert([item])` whose content carries non-JSON-native Python
   * types — a `uuid.UUID`, an `enum.Enum` member, a tz-aware `datetime`, a
   * `set`, a `tuple`.
   *
   * `insertDatasetItems` cannot express this and never will: its items are JSON
   * by the time the bridge reads them, so a UUID has already become a string
   * and a set a list. That normalisation is precisely what the content-hash
   * path performs, so sending it pre-normalised tests nothing. Here the field
   * carries the *kind* to build and the JSON value to build it FROM, and the
   * bridge materialises the object before `Dataset.insert` sees it.
   *
   * One insert per call, so posting twice compares the second digest against
   * what the backend stored rather than against an in-process cache.
   *
   * `accelerated` reports whether `orjson` answered in the bridge process. It
   * is diagnostic — the round trip must hold under either encoder — but a
   * failure is unreadable without knowing which one produced it.
   */
  insertTypedDatasetItem(args: {
    dataset_name: string;
    project_name: string;
    typed_content: Record<string, TypedValueSpec>;
    deduplication?: boolean;
    workspace?: string;
  }): Promise<{ dataset_id: string; inserted: number; accelerated: boolean }>;
  /**
   * One `Dataset.get_items(...)`, reduced to the item ids it returned **in the
   * order it returned them** — the property a concurrent paged read has to
   * preserve, and the one a set comparison would not notice losing.
   *
   * Omit a knob to exercise the SDK's own default for it; the bridge only
   * forwards the ones set here. `num_threads`, `chunk_size` and `nb_samples`
   * are deliberately unconstrained so a caller can assert the SDK's own
   * validation: an argument it refuses comes back as `value_error` carrying the
   * ValueError's message, with no items, rather than as a bridge failure.
   */
  readDatasetItems(args: {
    dataset_name: string;
    project_name: string;
    nb_samples?: number;
    num_threads?: number;
    chunk_size?: number;
    filter_string?: string;
    workspace?: string;
  }): Promise<{ item_ids: string[]; value_error: string | null }>;
  /**
   * A chunked `stream_items()` read with an insert committed part-way through
   * it — the scenario the read's version pin exists for.
   *
   * The interleaving is deterministic, not raced: the bridge consumes
   * `pause_after_chunks` chunks, runs the insert to completion, then consumes
   * the remaining pages, which are therefore all fetched against a backend that
   * already holds the new items. `chunk_size * (pause_after_chunks + 2 *
   * num_threads)` must stay well under the dataset size, or the reader's
   * look-ahead will have fetched everything before the insert lands and the
   * scenario silently degrades into an ordinary read.
   */
  readDatasetItemsWithMidReadInsert(args: {
    dataset_name: string;
    project_name: string;
    items: Array<Record<string, unknown>>;
    chunk_size: number;
    num_threads?: number;
    pause_after_chunks: number;
    workspace?: string;
  }): Promise<{
    item_ids: string[];
    chunk_sizes: number[];
    chunks_before_insert: number;
    inserted: number;
  }>;
  evaluateExperiment(args: {
    project_name: string;
    dataset_name: string;
    experiment_name: string;
    items: Array<Record<string, unknown>>;
    dataset_description?: string;
    workspace?: string;
  }): Promise<{
    experiment_id: string;
    experiment_name: string;
    dataset_id: string;
    item_count: number;
    scored_item_count: number;
    scores: Array<{
      dataset_item_id: string;
      input: string;
      expected_output: string;
      task_output: string;
      score_name: string;
      score_value: number;
    }>;
  }>;
  compareSeed(args: {
    project_name: string;
    dataset_name: string;
    items: Array<{ input: string; expected_output: string }>;
    experiments: Array<{ experiment_name: string; task_outputs: string[] }>;
    dataset_description?: string;
    workspace?: string;
  }): Promise<{
    dataset_id: string;
    dataset_name: string;
    item_count: number;
    experiments: Array<{
      experiment_id: string;
      experiment_name: string;
      scores: Array<{
        dataset_item_id: string;
        input: string;
        expected_output: string;
        task_output: string;
        score_name: string;
        score_value: number;
      }>;
    }>;
  }>;
  /**
   * Seed one dataset and score it with several `Readability` locales in a
   * SINGLE `evaluate()` run — the only shape that reaches textstat's
   * module-wide locale state from the scoring thread pool (opik#8318).
   *
   * Every score comes back with the uncontended `serial_value` for the same
   * text and language, so the caller can tell "the locale stopped being
   * applied" (languages stop differing) apart from "the lock stopped holding"
   * (a language differs from its own sequential score).
   */
  /**
   * One `evaluate()` run whose single metric returns a different kind of value
   * per item — finite, NaN, +-inf, None, an over-long string.
   *
   * The shape opik#9396 changed: a value that is not a finite real number is
   * now turned into a FAILED score rather than reaching the feedback batch.
   * Everything a caller needs to assert that comes back as data — the
   * per-score `scoring_failed`, the engine's replacement reason, the relocated
   * `original_reason`, the capped `original_value` — plus the console's own
   * mean and failed count, read off the statistics the report prints rather
   * than recomputed.
   *
   * `aggregate_mean` is null when every score failed: there is then no
   * denominator, and the statistics drop the metric entirely rather than
   * reporting a mean of nothing.
   */
  mixedScoreEvaluate(args: {
    project_name: string;
    dataset_name: string;
    experiment_name: string;
    metric_name: string;
    reason: string;
    items: Array<{ key: string; value_kind: MixedScoreKind }>;
    long_string_length?: number;
    task_threads?: number;
    dataset_description?: string;
    workspace?: string;
  }): Promise<MixedScoreEvaluateResult>;
  readabilityEvaluate(args: {
    project_name: string;
    dataset_name: string;
    experiment_name: string;
    items: Array<{ key: string; text: string }>;
    languages: string[];
    task_threads?: number;
    dataset_description?: string;
    workspace?: string;
  }): Promise<{
    experiment_id: string;
    experiment_name: string;
    dataset_id: string;
    item_count: number;
    scored_item_count: number;
    scores: Array<{
      dataset_item_id: string;
      key: string;
      language: string;
      metric_name: string;
      evaluated_value: number;
      serial_value: number;
      scoring_failed: boolean;
    }>;
  }>;
  /**
   * Score one text with one locale, with the failure reported rather than
   * raised. `error_type` is the exception's own class name, so an unknown
   * locale regressing from `MetricComputationError` back to pyphen's bare
   * `KeyError` is an assertion diff instead of a 500.
   */
  readabilityScore(args: { text: string; language: string }): Promise<{
    language: string;
    scored: boolean;
    value: number | null;
    reading_ease: number | null;
    error_type: string | null;
    error_message: string | null;
  }>;
  /**
   * `Experiment.get_items()` — the SDK read the estate has never driven.
   *
   * Every knob is optional so an omitted one exercises the SDK's own default
   * rather than a copy of it pinned in the suite. `idx` is the monotonic index
   * the caller wrote onto each dataset item, echoed back so a read can be
   * checked for order, gaps and duplicates without transferring whole rows.
   */
  /**
   * Several multi-page `search_traces` / `search_spans` reads of one project,
   * each with its own `max_batch_size`, reduced to the ids they returned.
   *
   * `max_batch_size` is why this exists: it is the only cheap way to make
   * `read_and_parse_full_stream` actually page. Every other estate call through
   * that function asks for fewer rows than one page holds, so the cursor
   * arithmetic opik#8411 rewrote has never run.
   *
   * Ids come back in the order the SDK assembled them and duplicates are NOT
   * collapsed — a re-served page is a duplicate, which is a finding.
   */
  streamReads(args: {
    project_name: string;
    trace_shapes?: StreamReadShape[];
    span_shapes?: StreamReadShape[];
    workspace?: string;
  }): Promise<{
    traces: Array<{ key: string; ids: string[] }>;
    spans: Array<{ key: string; ids: string[] }>;
  }>;
  readExperimentItems(args: {
    experiment_id: string;
    max_results?: number;
    page_size?: number;
    num_threads?: number;
    workspace?: string;
  }): Promise<{
    experiment_id: string;
    count: number;
    items: Array<{
      id: string;
      dataset_item_id: string;
      trace_id: string;
      idx: number | null;
    }>;
  }>;
  /**
   * `ExperimentsClient.find_experiment_items_for_dataset` — a DATASET-wide
   * experiment-item read, and a different method from `readExperimentItems`
   * above (`Experiment.get_items()`, one experiment, a different endpoint).
   *
   * `experiment_ids` is the discriminator rather than a filter: omit it and the
   * SDK resolves the dataset's own regular experiments and reads them through
   * the cursor stream opik#9588 added, grouped by dataset item; supply it and
   * the pre-existing paged read runs. The field is therefore optional here so a
   * caller can express "omitted", which is the arm under test.
   *
   * `error_type` carries the exception's class name when the call was REFUSED
   * — `experiment_ids` together with `dataset_versions` raises `ValueError`,
   * and an unknown version raises `DatasetVersionNotFound`. Both are documented
   * behaviours, so they come back as values to assert on rather than as a 500.
   */
  readDatasetExperimentItems(args: {
    dataset_name: string;
    project_name?: string;
    experiment_ids?: string[];
    dataset_versions?: string[];
    filter_string?: string;
    max_results?: number;
    page_size?: number;
    num_threads?: number;
    truncate?: boolean;
    workspace?: string;
  }): Promise<{
    count: number;
    items: Array<{
      id: string;
      dataset_item_id: string;
      trace_id: string;
      experiment_id: string | null;
      dataset_item_input: string | null;
    }>;
    error_type: string | null;
    error_message: string | null;
  }>;
  /**
   * `cancel_experiments(ids=[...])`, one of the bindings opik#9211 regenerated.
   *
   * Answers what the SDK call answered — nothing — rather than the experiments'
   * new state. The endpoint behind it replies 204 even for ids it is not
   * tracking, so "the call went through" and "the run stopped" are two claims;
   * read the second off `readExperimentLifecycle`.
   */
  cancelExperiments(args: {
    ids: string[];
    workspace?: string;
  }): Promise<{ requested: number; returned_none: boolean }>;
  /**
   * An experiment's `status`/`finished_at` as the regenerated Python client
   * deserialises them, through `Experiment.get_experiment_data()`.
   *
   * Nullable throughout on purpose: `ExperimentPublic` declares every field
   * optional, so a field a regen dropped arrives as `null` instead of raising —
   * which is why a caller has to assert the absence away before comparing.
   */
  readExperimentLifecycle(args: {
    experiment_id: string;
    workspace?: string;
  }): Promise<{
    experiment_id: string;
    status: string | null;
    finished_at: string | null;
    created_at: string | null;
    trace_count: number | null;
    dataset_item_count: number | null;
  }>;
  createTextPrompt(args: {
    name: string;
    prompt: string;
    description?: string;
    project_name?: string;
    workspace?: string;
  }): Promise<{ id: string; name: string }>;
  createChatPrompt(args: {
    name: string;
    messages: Array<{ role: string; content: string }>;
    description?: string;
    project_name?: string;
    workspace?: string;
  }): Promise<{ id: string; name: string }>;
  createTestSuite(args: {
    name: string;
    project_name: string;
    description?: string;
    global_assertions?: string[];
    runs_per_item?: number;
    pass_threshold?: number;
    items?: Array<{
      data: Record<string, unknown>;
      assertions?: string[];
      description?: string;
    }>;
    workspace?: string;
  }): Promise<{ id: string; name: string }>;
  /** `deduplication: false` stores identical test cases as separate items. */
  insertTestSuiteItems(args: {
    suite_name: string;
    project_name: string;
    items: Array<{
      data: Record<string, unknown>;
      assertions?: string[];
      description?: string;
    }>;
    deduplication?: boolean;
    workspace?: string;
    /**
     * Which client factory the suite being inserted into is obtained from.
     * `get_or_create` (the bridge's default) is what every other caller wants;
     * `list` reaches the suite through `get_test_suites()`. The two build a
     * suite object with different local content-hash state, and that state is
     * what decides whether an insert of an item the suite already holds is
     * deduplicated — so a spec covering dedup has to name the path it means.
     */
    resolve_via?: 'get_or_create' | 'list';
  }): Promise<{ suite_id: string; inserted: number }>;
  /**
   * `TestSuite.sync(...)` — make the suite MATCH a list, in one new version.
   *
   * Not `insertTestSuiteItems` with a shorter list. `insert` only ever adds
   * (deduplicating on the suite's local content hashes); `sync` plans against
   * `get_items()` and DELETES every suite item the list omits, which is the
   * first time any SDK entry point removes one. The plan is computed
   * client-side and applied in a single
   * `POST /datasets/{id}/items/changes`, so an over-wide delete answers 200
   * and takes the omitted items' experiment history with it.
   *
   * Exactly one of `items` (inline) and `sync_file` (the file form) may be
   * given — they are the method's own two signatures, and the file form refuses
   * `global_assertions`/`runs_per_item`/`pass_threshold` beside it because the
   * file sets them itself. `expect_error` is how that refusal is read as an
   * answer rather than as a 500; see the bridge route.
   *
   * Answers the suite RE-READ after the call, so a caller asserts what the
   * suite now holds. The suite-level assertions and policy are the things a
   * sync must leave untouched when it was not asked to change them, and
   * `version_name` is what says whether a new version was cut at all — a
   * repeated sync that changed nothing must not cut one.
   */
  syncTestSuite(args: {
    suite_name: string;
    project_name: string;
    items?: Array<{
      data: Record<string, unknown>;
      assertions?: string[];
      description?: string;
    }>;
    sync_file?: {
      items: Array<{
        data: Record<string, unknown>;
        assertions?: string[];
        description?: string;
      }>;
      global_assertions?: string[];
      runs_per_item?: number;
      pass_threshold?: number;
    };
    global_assertions?: string[];
    runs_per_item?: number;
    pass_threshold?: number;
    expect_error?: boolean;
    workspace?: string;
  }): Promise<{
    suite_id: string;
    /** The exception type name, or null when `sync` returned normally. */
    error_type: string | null;
    error_message: string | null;
    global_assertions: string[];
    runs_per_item: number | null;
    pass_threshold: number | null;
    version_name: string | null;
  }>;
  /**
   * Write a suite version whose llm_judge evaluator schema carries item TYPES.
   *
   * Not expressible through `createTestSuite`: every public entry point for
   * suite-level assertions takes plain strings and writes every item as
   * `BOOLEAN`, so the `INTEGER`/`DOUBLE` branch opik#8557 added is unreachable
   * from the shorthand. The bridge builds the config from the same strings the
   * shorthand would and replaces only each item's `type`, so the type is the
   * single variable.
   *
   * Answers the suite re-read from the backend, so a caller asserts the round
   * trip rather than the request it sent.
   */
  setTestSuiteEvaluatorSchema(args: {
    suite_name: string;
    project_name: string;
    schema_items: Array<{
      name: string;
      type: 'BOOLEAN' | 'INTEGER' | 'DOUBLE';
      description: string;
    }>;
    workspace?: string;
  }): Promise<{
    suite_id: string;
    version_name: string | null;
    global_assertions: string[];
    schema_items: Array<{
      name: string;
      type: 'BOOLEAN' | 'INTEGER' | 'DOUBLE';
      description: string;
    }>;
  }>;
  runTestSuite(args: {
    suite_name: string;
    project_name: string;
    task_output: string;
    experiment_name: string;
    judge_model?: string;
    workspace?: string;
    /**
     * Return every assertion score result the run produced, per item and run.
     *
     * Opt-in because a run judged by a real model carries model prose in its
     * reasons, which nothing deterministic can assert on. The one shape worth
     * reading is the mechanical one: a schema item whose type the judge cannot
     * score, where the SDK builds the result itself without a provider call.
     */
    include_assertions?: boolean;
  }): Promise<{
    experiment_id: string | null;
    experiment_name: string | null;
    pass_rate: number | null;
    items_passed: number;
    items_failed: number;
    items_total: number;
    /**
     * The dataset item ids the run produced a result for.
     *
     * Distinct from `items_total`: a run that covered one item twice and
     * another never still reports the right total, so "every item was covered"
     * is a question about this set.
     */
    item_ids: string[];
    /**
     * `null` unless `include_assertions` asked for them — which keeps "the
     * caller did not ask" distinct from "the run produced no assertion
     * results", the second being a real and interesting answer.
     */
    item_assertions:
      | Array<{
          dataset_item_id: string;
          trial_id: number;
          name: string;
          value: number;
          reason: string | null;
          category_name: string | null;
          scoring_failed: boolean;
          metadata: Record<string, unknown> | null;
        }>
      | null;
    total_time: number | null;
  }>;
  createAnnotationQueue(args: {
    project_name: string;
    name: string;
    trace_ids: string[];
    feedback_definition_names?: string[];
    workspace?: string;
  }): Promise<{ id: string; name: string }>;
  /**
   * Run `opik.evaluation.evaluate_threads` over one seeded thread with a
   * deterministic fixed-score metric.
   *
   * `context_metadata_key` is three-valued in effect: omitted/undefined means
   * the SDK is called WITHOUT `trace_context_transform` at all (the caller
   * shape that predates it), a string means it is called with a transform
   * reading that key off `trace.metadata`.
   */
  evaluateThreads(args: {
    project_name: string;
    eval_project_name: string;
    thread_id: string;
    trace_input_key: string;
    trace_output_key: string;
    metric_name: string;
    score_value: number;
    score_reason: string;
    context_metadata_key?: string;
    workspace?: string;
  }): Promise<{
    thread_id: string;
    eval_project_name: string;
    scores: Array<{ name: string; value: number; reason: string | null }>;
    /**
     * The conversation the metric received, verbatim. Messages are
     * `Record<string, unknown>` rather than a shaped type on purpose: whether
     * the `context` key is PRESENT is the fact callers assert on, and an
     * optional typed field would erase the difference between absent and null.
     */
    conversation: Array<Record<string, unknown>>;
  }>;
  /**
   * Drive `opik.integrations.ollama.track_ollama` through a sequence of
   * `chat()` calls against a mock `/api/chat` the bridge serves itself.
   *
   * One call rather than one per `chat()`, because the facts under test do not
   * survive being split: the `opik_tracked` guard needs two `track_ollama`
   * calls on the SAME client object, and the nested case needs an
   * `@opik.track` frame around one of the calls. See the route's own header.
   *
   * Returns only what lives in the bridge's process — what each call returned,
   * and whether the double-wrap was a no-op. The spans the tracker wrote are
   * the caller's to read back over REST, which is where a wrong provider,
   * model, usage key or parent is observable.
   */
  trackedOllamaChats(args: {
    project_name: string;
    /** Echoed by the mock onto every chunk, so the span's `model` is this value. */
    model: string;
    prompt: string;
    calls: Array<{
      /** Echoed back, so a result is matched to its call and not to its position. */
      label: string;
      stream?: boolean;
      use_async?: boolean;
      /** Overrides the `ollama` default `track_ollama` records on the span. */
      provider?: string;
      /** Makes the call from inside an `@opik.track` function of this name. */
      parent_name?: string;
    }>;
    workspace?: string;
  }): Promise<{
    double_track_is_noop: boolean;
    calls: Array<{
      label: string;
      content: string;
      model: string;
      /**
       * Chunks a streamed call yielded; 0 for a non-streamed one. Asserted, not
       * decoration: "the streamed call produced one span" only means
       * aggregation happened if the stream really arrived in pieces.
       */
      chunk_count: number;
    }>;
  }>;
  /**
   * Drive `@opik.track` over a GENERATOR that the consumer stops reading early,
   * in every shape a user stops one in.
   *
   * One call rather than one per shape, for the reason the route's header gives:
   * the two controls (`exhaust`, `plain_function`) are only worth anything
   * beside the early-exit shapes in the SAME run, because a trace missing from
   * a run where the controls also went missing says nothing about generators.
   *
   * Returns only what lives in the bridge's process — what each consumer
   * actually received before it stopped, and whether the `consumer_raises`
   * shape really raised. The traces and spans the decorator wrote are the
   * caller's to read back over REST, which is where "the whole trace was
   * dropped" (the pre-opik#8518 behaviour) is observable.
   */
  trackedGeneratorCalls(args: {
    project_name: string;
    /**
     * What the generator yields, in order. Passed in rather than fixed in the
     * bridge so the caller can derive the span output it expects — the
     * decorator records the consumed items joined with no separator.
     */
    items: string[];
    calls: Array<{
      /** Also the tracked function's name, so the trace is addressable by it. */
      label: string;
      shape:
        | 'break_after'
        | 'bare_next'
        | 'islice'
        | 'consumer_raises'
        | 'exhaust'
        | 'plain_function';
      /** Items the consumer takes before stopping; ignored by the two controls. */
      take?: number;
    }>;
    workspace?: string;
  }): Promise<{
    calls: Array<{
      label: string;
      /**
       * What the consumer received before it stopped — the fact that exists
       * only inside the bridge, and what makes the span's recorded output
       * assertable rather than merely present.
       */
      consumed: string[];
      /** The exception type the consumer caught, for `consumer_raises`; null otherwise. */
      caught: string | null;
    }>;
  }>;
  /**
   * Log one `@opik.track`ed trace whose input, output and metadata carry numpy
   * scalars, and a second built from the equivalent plain Python values.
   *
   * The payload is built inside the bridge rather than passed in, and it has to
   * be: a numpy scalar has no JSON spelling, so a value sent through this
   * request body would already have been converted by the time the SDK saw it —
   * which is the conversion under test. See `routes/numpy_payloads.py`.
   *
   * Both traces go into one project in one request, so the project holds
   * exactly these two rows and a filtered read over it can be asserted by
   * exhaustion rather than by the caller finding its own row.
   */
  numpyPayloadTraces(args: {
    project_name: string;
    numpy_trace_name: string;
    control_trace_name: string;
    workspace?: string;
  }): Promise<{
    numpy_trace_id: string;
    control_trace_id: string;
    /**
     * The control payload as the plain-Python dict the bridge built it from —
     * what `jsonable_encoder.encode` must produce for the numpy payload too.
     * The caller is expected to compare it to its own literal rather than take
     * it on trust, so a change on the bridge side fails loudly instead of
     * quietly redefining the expectation.
     */
    expected: Record<string, unknown>;
    /** Diagnostic only — nothing asserts a numpy version. */
    numpy_version: string;
  }>;
}

export class PythonSdkBridgeError extends Error {
  readonly status: number;
  readonly endpoint: string;
  readonly detail: unknown;

  constructor(args: { status: number; endpoint: string; detail: unknown; message: string }) {
    super(args.message);
    this.name = 'PythonSdkBridgeError';
    this.status = args.status;
    this.endpoint = args.endpoint;
    this.detail = args.detail;
  }
}

const DEFAULT_BRIDGE_URL = 'http://localhost:5175';
const REQUEST_TIMEOUT_MS = 30_000;

export function makePythonSdkClient(opts: { bridgeUrl?: string } = {}): PythonSdkClient {
  const bridgeUrl = opts.bridgeUrl ?? process.env.OPIK_SDK_DRIVER_URL ?? DEFAULT_BRIDGE_URL;

  async function request<TResponse>(
    method: 'GET' | 'POST' | 'DELETE',
    path: string,
    body?: unknown,
    opts: { timeoutMs?: number } = {},
  ): Promise<TResponse> {
    const endpoint = `${method} ${path}`;
    const timeoutMs = opts.timeoutMs ?? REQUEST_TIMEOUT_MS;
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), timeoutMs);
    try {
      const headers: Record<string, string> = {};
      if (body !== undefined) headers['content-type'] = 'application/json';
      // Read OPIK_API_KEY at request time so the minted key from globalSetup
      // is picked up after the bridge has already spawned.
      const apiKey = process.env.OPIK_API_KEY;
      if (apiKey) headers['X-Opik-Api-Key'] = apiKey;
      let res: Response;
      try {
        res = await fetch(`${bridgeUrl}${path}`, {
          method,
          headers: Object.keys(headers).length > 0 ? headers : undefined,
          body: body !== undefined ? JSON.stringify(body) : undefined,
          signal: ctrl.signal,
        });
      } catch (err) {
        if (ctrl.signal.aborted) {
          throw new PythonSdkBridgeError({
            status: 0,
            endpoint,
            detail: 'client-timeout',
            message: `opik-sdk-driver ${endpoint} aborted after ${timeoutMs}ms (client-side timeout — the bridge or backend did not respond in time)`,
          });
        }
        throw err;
      }
      if (res.ok) {
        return (await res.json()) as TResponse;
      }
      const text = await res.text();
      let detail: unknown;
      try {
        detail = JSON.parse(text);
      } catch {
        detail = text;
      }
      const summary =
        typeof detail === 'object' && detail !== null && 'detail' in detail
          ? JSON.stringify((detail as { detail: unknown }).detail)
          : text.slice(0, 200);
      throw new PythonSdkBridgeError({
        status: res.status,
        endpoint,
        detail,
        message: `opik-sdk-driver ${endpoint} -> ${res.status}: ${summary}`,
      });
    } finally {
      clearTimeout(timer);
    }
  }

  /**
   * Run a bridge write, standing off and retrying while it is rate-limited.
   *
   * Project creation is the first call almost every SDK-seeded spec makes, so
   * on a shared cloud workspace a burst of parallel workers can spend the
   * per-workspace budget before any of them reaches its subject. A 429 there
   * fails the whole spec in `Before Hooks`, reporting an ingestion budget as a
   * product defect.
   *
   * Matched on the typed `status`, not the message: a generated id containing
   * `429` would otherwise make an unrelated 4xx look retryable. Only 429 is
   * retried — any other status is a real error and must surface at once — and a
   * rate limit outlasting the whole backoff still throws, because by then it is
   * not a burst.
   */
  async function withRateLimitRetry<T>(write: () => Promise<T>): Promise<T> {
    const backoffMs = [2_000, 5_000, 10_000, 20_000];
    for (let attempt = 0; ; attempt++) {
      try {
        return await write();
      } catch (err) {
        const rateLimited = err instanceof PythonSdkBridgeError && err.status === 429;
        if (!rateLimited || attempt >= backoffMs.length) throw err;
        await new Promise((resolve) => setTimeout(resolve, backoffMs[attempt]));
      }
    }
  }

  return {
    async createProject({ name, workspace }) {
      return withRateLimitRetry(() =>
        request<{ id: string; name: string }>('POST', '/projects', { name, workspace }),
      );
    },
    async createTrace(args) {
      return request<{ id: string; name: string; project_id: string }>('POST', '/traces', args);
    },
    async createNestedTrace(args) {
      // The route confirms the trace and its spans are queryable before
      // returning, and that read-back is rate-limited on shared cloud
      // workspaces: a 429 makes the SDK back off for up to a minute, which is
      // slow but not a failure. Aborting at the default 30s would turn a
      // throttled seed into a red test.
      return request<{ id: string; name: string; project_id: string; span_count: number }>(
        'POST',
        '/traces/nested',
        args,
        { timeoutMs: 150_000 },
      );
    },
    async createFeedbackDefinition(args) {
      return request<{ id: string; name: string }>('POST', '/feedback-definitions', args);
    },
    async deleteFeedbackDefinition({ id }) {
      await request<{ deleted: boolean }>('DELETE', `/feedback-definitions/${id}`);
    },
    async createDataset(args) {
      return request<{ id: string; name: string }>('POST', '/datasets', args);
    },
    async insertDatasetItems(args) {
      // Multi-batch inserts against a cloud backend outlive the default budget
      // when the workspace is being rate-limited, and a client-side abort here
      // would leave a half-written dataset behind.
      return request<{
        dataset_id: string;
        inserted: number;
        compression_enabled: boolean;
        value_error: string | null;
      }>('POST', '/datasets/insert-items', args, { timeoutMs: 180_000 });
    },
    async insertDatasetItemsSession(args) {
      // Same budget as insertDatasetItems, and for the same reason — except
      // this route runs several inserts back to back inside one request.
      return request<{ dataset_id: string; inserted: number[] }>(
        'POST',
        '/datasets/insert-items-session',
        args,
        { timeoutMs: 180_000 },
      );
    },
    async insertDatasetItemsRetryAfterFailedFunnel(args) {
      // Three inserts and three reads back to back in one request, so the same
      // budget as the other session route.
      return request<{
        dataset_id: string;
        aborted_insert_error: string;
        items_after_aborted_insert: number;
        items_after_retry: number;
        items_after_repeat: number;
      }>('POST', '/datasets/insert-retry-after-failed-funnel', args, { timeoutMs: 180_000 });
    },
    async insertTypedDatasetItem(args) {
      // One item, but the same cloud rate-limiting exposure as the other insert
      // routes — and an abort here would leave the dataset half-written, which
      // is the state this spec's dedup assertion cannot tell apart from a bug.
      return request<{ dataset_id: string; inserted: number; accelerated: boolean }>(
        'POST',
        '/datasets/insert-typed-item',
        args,
        { timeoutMs: 180_000 },
      );
    },
    async readDatasetItems(args) {
      // A multi-page read of a few thousand items is well inside the default
      // budget, but a `num_threads=1` pass over small chunks is not.
      return request<{ item_ids: string[]; value_error: string | null }>(
        'POST',
        '/datasets/read-items',
        args,
        { timeoutMs: 180_000 },
      );
    },
    async readDatasetItemsWithMidReadInsert(args) {
      // Holds a whole chunked read AND an insert open on one request.
      return request<{
        item_ids: string[];
        chunk_sizes: number[];
        chunks_before_insert: number;
        inserted: number;
      }>('POST', '/datasets/read-with-mid-read-insert', args, { timeoutMs: 180_000 });
    },
    async compareSeed(args) {
      return request<{
        dataset_id: string;
        dataset_name: string;
        item_count: number;
        experiments: Array<{
          experiment_id: string;
          experiment_name: string;
          scores: Array<{
            dataset_item_id: string;
            input: string;
            expected_output: string;
            task_output: string;
            score_name: string;
            score_value: number;
          }>;
        }>;
      }>('POST', '/experiments/compare-seed', args);
    },
    async mixedScoreEvaluate(args) {
      return request<MixedScoreEvaluateResult>(
        'POST',
        '/experiments/mixed-score-evaluate',
        args,
        {
          // One evaluate() over a handful of items, all local computation —
          // but behind a dataset create and an experiment write against a
          // cloud backend, same as readabilityEvaluate.
          timeoutMs: 120_000,
        },
      );
    },
    async readabilityEvaluate(args) {
      return request<{
        experiment_id: string;
        experiment_name: string;
        dataset_id: string;
        item_count: number;
        scored_item_count: number;
        scores: Array<{
          dataset_item_id: string;
          key: string;
          language: string;
          metric_name: string;
          evaluated_value: number;
          serial_value: number;
          scoring_failed: boolean;
        }>;
      }>('POST', '/experiments/readability-evaluate', args, {
        // One evaluate() plus one sequential reference score per (item,
        // language). All local computation, but it runs behind a dataset
        // create and an experiment write against a cloud backend.
        timeoutMs: 120_000,
      });
    },
    async readabilityScore(args) {
      return request<{
        language: string;
        scored: boolean;
        value: number | null;
        reading_ease: number | null;
        error_type: string | null;
        error_message: string | null;
      }>('POST', '/metrics/readability-score', args);
    },
    async streamReads(args) {
      // Several whole multi-page reads of one project on a single request, and
      // against a cloud backend each of them is a burst of paged reads under a
      // per-workspace rate limit. The SDK backs off internally, which is slow
      // rather than a failure — aborting at the default 30s would turn a
      // throttled read into a red test.
      return request<{
        traces: Array<{ key: string; ids: string[] }>;
        spans: Array<{ key: string; ids: string[] }>;
      }>('POST', '/traces/stream-reads', args, { timeoutMs: 300_000 });
    },
    async readExperimentItems(args) {
      return request<{
        experiment_id: string;
        count: number;
        items: Array<{
          id: string;
          dataset_item_id: string;
          trace_id: string;
          idx: number | null;
        }>;
      }>('POST', '/experiments/read-items', args, {
        // A full read of a multi-page experiment against a cloud backend is
        // several round trips deep, and the sequential arms (num_threads=1 at
        // a small page size) are deliberately the slowest way to do it.
        timeoutMs: 300_000,
      });
    },
    async readDatasetExperimentItems(args) {
      return request<{
        count: number;
        items: Array<{
          id: string;
          dataset_item_id: string;
          trace_id: string;
          experiment_id: string | null;
          dataset_item_input: string | null;
        }>;
        error_type: string | null;
        error_message: string | null;
      }>('POST', '/experiments/read-dataset-items', args, {
        // The no-`experiment_ids` arm drains a server-side cursor experiment by
        // experiment, so one call here is as many round trips as the dataset has
        // pages — past the default on a cloud backend under a rate limit.
        timeoutMs: 300_000,
      });
    },
    async cancelExperiments(args) {
      return request<{ requested: number; returned_none: boolean }>(
        'POST',
        '/experiments/cancel',
        args,
      );
    },
    async readExperimentLifecycle(args) {
      return request<{
        experiment_id: string;
        status: string | null;
        finished_at: string | null;
        created_at: string | null;
        trace_count: number | null;
        dataset_item_count: number | null;
      }>('POST', '/experiments/lifecycle', args);
    },
    async createTextPrompt(args) {
      return request<{ id: string; name: string }>('POST', '/prompts/text', args);
    },
    async createChatPrompt(args) {
      return request<{ id: string; name: string }>('POST', '/prompts/chat', args);
    },
    async evaluateExperiment(args) {
      return request<{
        experiment_id: string;
        experiment_name: string;
        dataset_id: string;
        item_count: number;
        scored_item_count: number;
        scores: Array<{
          dataset_item_id: string;
          input: string;
          expected_output: string;
          task_output: string;
          score_name: string;
          score_value: number;
        }>;
      }>('POST', '/experiments/evaluate', args);
    },
    async createTestSuite(args) {
      return request<{ id: string; name: string }>('POST', '/test-suites', args);
    },
    async insertTestSuiteItems(args) {
      return request<{ suite_id: string; inserted: number }>(
        'POST',
        '/test-suites/insert-items',
        args,
      );
    },
    async syncTestSuite(args) {
      return request<{
        suite_id: string;
        error_type: string | null;
        error_message: string | null;
        global_assertions: string[];
        runs_per_item: number | null;
        pass_threshold: number | null;
        version_name: string | null;
      }>('POST', '/test-suites/sync', args);
    },
    async setTestSuiteEvaluatorSchema(args) {
      return request<{
        suite_id: string;
        version_name: string | null;
        global_assertions: string[];
        schema_items: Array<{
          name: string;
          type: 'BOOLEAN' | 'INTEGER' | 'DOUBLE';
          description: string;
        }>;
      }>('POST', '/test-suites/evaluator-schema', args);
    },
    async runTestSuite(args) {
      // Runs real LLM judge calls across every item/run in the suite, which
      // routinely outlives the default 30s budget on a loaded cloud
      // workspace. Aborting early would turn a slow run into a red test.
      // Capped at 90s, not the caller's full test.setTimeout(120_000), to
      // leave headroom for the UI verification steps that follow this call.
      return request<{
        experiment_id: string | null;
        experiment_name: string | null;
        pass_rate: number | null;
        items_passed: number;
        items_failed: number;
        items_total: number;
        item_ids: string[];
        item_assertions:
          | Array<{
              dataset_item_id: string;
              trial_id: number;
              name: string;
              value: number;
              reason: string | null;
              category_name: string | null;
              scoring_failed: boolean;
              metadata: Record<string, unknown> | null;
            }>
          | null;
        total_time: number | null;
      }>('POST', '/test-suites/run', args, { timeoutMs: 90_000 });
    },
    async createAnnotationQueue(args) {
      return request<{ id: string; name: string }>('POST', '/annotation-queues', args);
    },
    async evaluateThreads(args) {
      // The route blocks until the seeded thread has been aggregated (thread
      // rollup is eventually consistent) and only then runs the evaluation, so
      // its budget has to cover both. Aborting at the default 30s would turn a
      // slow rollup into a red test.
      return request<{
        thread_id: string;
        eval_project_name: string;
        scores: Array<{ name: string; value: number; reason: string | null }>;
        conversation: Array<Record<string, unknown>>;
      }>('POST', '/threads/evaluate', args, { timeoutMs: 150_000 });
    },
    async trackedOllamaChats(args) {
      // One request makes every call in the sequence and then flushes the
      // tracker, so the budget covers all of them plus the upload — which is
      // rate-limited on a shared cloud workspace, where a 429 makes the SDK
      // back off. The provider itself is local and instant.
      return request<{
        double_track_is_noop: boolean;
        calls: Array<{
          label: string;
          content: string;
          model: string;
          chunk_count: number;
        }>;
      }>('POST', '/integrations/ollama/chat', args, { timeoutMs: 150_000 });
    },
    async trackedGeneratorCalls(args) {
      // One request makes every call in the sequence, collects the dropped
      // generators and then flushes — so the budget covers all of them plus the
      // upload, which is rate-limited on a shared cloud workspace where a 429
      // makes the SDK back off. The generators themselves are local and instant.
      return request<{
        calls: Array<{
          label: string;
          consumed: string[];
          caught: string | null;
        }>;
      }>('POST', '/traces/track-generator', args, { timeoutMs: 150_000 });
    },
    async numpyPayloadTraces(args) {
      // One request logs both traces, flushes once and reads both back by id
      // before answering, so the budget has to cover the upload — which is
      // rate-limited on a shared cloud workspace, where a 429 makes the SDK
      // back off for up to a minute.
      return request<{
        numpy_trace_id: string;
        control_trace_id: string;
        expected: Record<string, unknown>;
        numpy_version: string;
      }>('POST', '/traces/numpy-payload', args, { timeoutMs: 150_000 });
    },
  };
}
