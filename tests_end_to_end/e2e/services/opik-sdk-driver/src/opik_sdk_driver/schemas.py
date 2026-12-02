from typing import Any, Literal

from pydantic import BaseModel, ConfigDict


class ProjectCreate(BaseModel):
    # Reject unknown fields so a typo like `wokspace` fails 422 instead of
    # silently defaulting to the bridge's env workspace.
    model_config = ConfigDict(extra="forbid")

    name: str
    workspace: str | None = None


class ProjectResponse(BaseModel):
    id: str
    name: str


class TraceCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    name: str
    input: str
    output: str
    # Groups this trace with others sharing the same value into a conversation
    # thread, the unit the Logs Threads view renders.
    thread_id: str | None = None
    workspace: str | None = None


class TraceResponse(BaseModel):
    id: str
    name: str
    project_id: str


class SpanSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    type: str = "general"
    input: dict[str, Any] | None = None
    output: dict[str, Any] | None = None
    metadata: dict[str, Any] | None = None
    # LLM-span fields. usage keys follow the OpenAI shape (prompt_tokens,
    # completion_tokens, total_tokens) so the UI renders token counts; model +
    # provider + total_cost drive the cost cell.
    model: str | None = None
    provider: str | None = None
    usage: dict[str, int] | None = None
    total_cost: float | None = None
    # Index into the same request's spans list identifying this span's parent.
    # None means the span is a direct child of the trace (a root span).
    parent_index: int | None = None


class ErrorInfoSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    exception_type: str
    message: str
    traceback: str | None = None


class NestedTraceCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    name: str
    input: dict[str, Any] | None = None
    output: dict[str, Any] | None = None
    metadata: dict[str, Any] | None = None
    tags: list[str] | None = None
    thread_id: str | None = None
    feedback_scores: list[dict[str, Any]] | None = None
    spans: list[SpanSeed]
    workspace: str | None = None
    # Sets the trace's own error_info (as opposed to a span's), driving the
    # Traces table's Errors column/explain target. None means no trace-level error.
    error_info: ErrorInfoSeed | None = None
    # Backdates start_time by this many seconds and sets end_time to now, so the
    # trace renders a specific Duration cell value. None leaves both start_time
    # and end_time unset, which the UI renders as Duration "NA" — the same shape
    # as the SDK's own not-yet-ended traces.
    duration_seconds: float | None = None
    # Ages the whole trace by this many days: it gets a client-supplied UUIDv7
    # id stamped at that instant, and its timestamps move back with it. Time
    # windows on the read paths (notably GET /v1/private/projects/stats) are
    # applied to the timestamp embedded in the id, not to start_time, so this
    # is what places a trace deterministically inside or outside a rolling
    # window. None keeps the SDK's own behaviour: a server-fresh id stamped now.
    age_days: float | None = None


class NestedTraceResponse(BaseModel):
    id: str
    name: str
    project_id: str
    span_count: int


class FeedbackDefinitionCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    # Numerical definition bounds. The UI's manual-score editor only renders a
    # named-score control once a matching feedback definition exists in the
    # workspace, so tests seed one before annotating through the panel.
    min: float = 0.0
    max: float = 1.0
    workspace: str | None = None


class FeedbackDefinitionResponse(BaseModel):
    id: str
    name: str


class DatasetCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    project_name: str
    description: str | None = None
    items: list[dict[str, Any]] | None = None
    workspace: str | None = None


class DatasetResponse(BaseModel):
    id: str
    name: str


class DatasetInsertItemsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str
    items: list[dict[str, Any]]
    # Worker threads Dataset.insert uses to upload this call's batches. 1 (the
    # SDK default) uploads them sequentially; >1 uploads them in parallel, and
    # both paths must land in ONE dataset version with identical counters.
    # Parallel upload needs a backend >= MIN_BACKEND_VERSION_FOR_PARALLEL_INSERT
    # (2.2.8); against an older one the SDK silently falls back to sequential.
    #
    # A plain int, not a constrained one, and for the same reason as on the read
    # request: the SDK's own validation of it (0, negative) and its clamp at
    # DATASET_ITEMS_WRITE_MAX_THREADS are part of what a caller reads this route
    # to assert, so pydantic must not reject those values before the SDK sees
    # them.
    num_threads: int = 1
    # Mirrors Dataset.insert's own default. False bypasses the content-hash
    # dedup path entirely: every item is sent as-is, so identical content
    # inserted twice is stored twice.
    deduplication: bool = True
    # Whether the item batches are gzipped on the wire. None leaves the
    # deployment's own setting in place; False selects the uncompressed upload
    # arm, where the send pool joins and ships raw chunks instead of the writer
    # emitting a compressed stream. Both arms must store identical items, and
    # the response reports which one actually ran.
    enable_json_request_compression: bool | None = None
    workspace: str | None = None


class DatasetInsertItemsResponse(BaseModel):
    dataset_id: str
    # Items handed to Dataset.insert(), not what the backend stored after
    # deduplication. Zero when `value_error` is set — which is what the SDK
    # rejecting the arguments means, but NOT what a ValueError raised partway
    # through an upload would mean. Read the dataset back to learn what landed
    # rather than inferring it from this.
    inserted: int
    # Whether this upload's bodies were gzipped, read back off the client that
    # was built rather than echoed from the request. A caller comparing a
    # compressed run against an uncompressed one has to be able to show the two
    # arms genuinely differed; an echoed flag would agree with itself even if
    # the override never reached the transport.
    compression_enabled: bool
    # The ValueError message when the SDK rejected the arguments, else None. The
    # route answers 200 either way so the caller can assert on the message, the
    # same contract as /datasets/read-items. Validation runs before any batch is
    # sent, so a rejected insert leaves the dataset exactly as it was.
    value_error: str | None = None


class TypedValue(BaseModel):
    """One dataset-item field, named by the Python type it must be built as.

    Everything on `/datasets/insert-items` arrives as JSON, so by the time the
    bridge sees it a `uuid.UUID` is already a string and a `set` is already a
    list — which is exactly the normalisation the content-hash path exists to
    perform, and therefore the thing a caller cannot test through that route.
    This carries the *instruction* over the wire instead of the value, and the
    bridge materialises the real Python object before `Dataset.insert` ever
    sees it.

    `value` is the JSON form the object is built FROM, not what it must store
    as; the caller asserts the stored form against the backend afterwards.
    """

    model_config = ConfigDict(extra="forbid")

    kind: Literal["float", "uuid", "enum", "datetime", "set", "tuple"]
    value: Any


class DatasetInsertTypedItemRequest(BaseModel):
    """Insert ONE item whose content carries non-JSON-native Python types.

    `Dataset.insert` hashes an item's content to decide whether it has already
    been stored, and a value the encoder cannot represent natively reaches that
    digest through `streaming_writer.encode_flexible` — a UUID becomes a string,
    an Enum its value, a set a canonically-ordered list. None of those survive
    the round trip as themselves, so the digest of the live object has to equal
    the digest of the JSON it becomes, or an item could never deduplicate
    against its own stored form.

    One insert per request, deliberately: the bridge builds a fresh client (and
    therefore a `Dataset` whose hash cache starts unsynced) per request, so a
    caller posting this twice gets the second insert's digest compared against
    what the backend actually stored rather than against an in-process cache.
    That is the comparison worth making, and a repeat loop inside one request
    would quietly avoid it.
    """

    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str
    typed_content: dict[str, TypedValue]
    deduplication: bool = True
    workspace: str | None = None


class DatasetInsertTypedItemResponse(BaseModel):
    dataset_id: str
    inserted: int
    # Which JSON encoder answered in the process that computed the digest.
    # Diagnostic only — the round trip must hold either way — but a caller
    # reading a failure needs to know which one it was looking at, because the
    # two do not produce identical bytes for every value.
    accelerated: bool


class DatasetInsertCall(BaseModel):
    """One `Dataset.insert(...)` inside an insert-items-session request."""

    model_config = ConfigDict(extra="forbid")

    items: list[dict[str, Any]]
    num_threads: int = 1
    deduplication: bool = True


class DatasetInsertItemsSessionRequest(BaseModel):
    """Several inserts against ONE `Dataset` object, in one client session.

    `/datasets/insert-items` builds a fresh client (and therefore a fresh
    `Dataset`) per call, and a backend-fetched `Dataset` starts with its local
    hash cache marked unsynced — so cross-call sequencing can never observe
    what a `deduplication=False` insert does to that cache mid-session. This
    route keeps one `Dataset` alive across the whole sequence, which is the
    only way a spec can tell "the cache was invalidated and re-synced" apart
    from "a brand new object synced because it always does".
    """

    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str
    inserts: list[DatasetInsertCall]
    workspace: str | None = None


class DatasetInsertItemsSessionResponse(BaseModel):
    dataset_id: str
    # One entry per insert in `inserts`, in order — the item count handed to
    # that call, not what the backend stored after deduplication.
    inserted: list[int]


class DatasetInsertRetryAfterFailureRequest(BaseModel):
    """One `Dataset` object driven through an ABORTED insert and then a retry.

    The whole sequence has to live in one request for the same reason
    `/datasets/insert-items-session` exists — the bridge builds a fresh client
    per call, and the defect under test (opik#9393) is only reachable on an
    object whose local hash cache survived a failed insert. Across two HTTP
    calls the retry would re-sync no matter what the first insert did, and the
    test could not fail.

    The intermediate item counts are reported back rather than left for the
    caller to read, because the caller cannot observe the moment between the
    two inserts at all. They are read through a SEPARATE `get_dataset()` so the
    subject object's cache is not touched by the reading.
    """

    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str
    # Fed to the aborted insert as a generator that yields all of them and then
    # raises, and then handed to the retry as a plain list. Small on purpose:
    # the SDK batches at 1000 items, so a count below that means the aborted
    # insert never flushes and nothing it hashed reaches the backend — which is
    # the state a retry has to recover from.
    items: list[dict[str, Any]]
    workspace: str | None = None


class DatasetInsertRetryAfterFailureResponse(BaseModel):
    dataset_id: str
    # str() of the exception the aborted insert raised. The route fails with a
    # 500 if it raised nothing, rather than reporting None: an insert that
    # completed means the seed never reached the state under test, and every
    # count below would then be asserted against the wrong scenario.
    aborted_insert_error: str
    # Items the backend holds after the aborted insert. Expected to be zero —
    # the generator raises before the first batch is flushed — and read rather
    # than assumed, because "the retry stored everything" is only the fix if
    # the items were genuinely missing beforehand.
    items_after_aborted_insert: int
    # Items the backend holds after re-inserting the SAME items on the SAME
    # object with deduplication left at its default. This is the number the fix
    # changes: without the cache invalidation the retry skips every item as a
    # duplicate and this stays at items_after_aborted_insert.
    items_after_retry: int
    # Items after a THIRD insert of the same items, so the caller can assert the
    # invalidation did not simply disable deduplication from then on.
    items_after_repeat: int


class DatasetReadItemsRequest(BaseModel):
    """One `Dataset.get_items(...)` call, with its read knobs exposed verbatim.

    `num_threads`/`chunk_size`/`nb_samples` are plain ints rather than
    constrained ones on purpose: the SDK's own validation of them (0, negative,
    over the chunk cap) is part of what a caller reads this route to assert, so
    pydantic must not reject those values before the SDK sees them.
    """

    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str
    # Omitted keys are left to the SDK's defaults rather than restated here, so
    # a caller asking for "the defaults" really gets them.
    nb_samples: int | None = None
    num_threads: int | None = None
    chunk_size: int | None = None
    filter_string: str | None = None
    workspace: str | None = None


class DatasetReadItemsResponse(BaseModel):
    """What one read returned, or why the SDK refused to start it.

    Items are reduced to their ids in dataset order: a caller comparing two
    reads is asserting which items came back and in what order, and shipping
    whole payloads back over the bridge for a few-thousand-item dataset is a
    cost with no assertion behind it.
    """

    item_ids: list[str]
    # The ValueError message when the SDK rejected the arguments, else None. The
    # route answers 200 either way so the caller can assert on the message; a
    # rejected read has no items, never an empty result that looks like one.
    value_error: str | None = None


class DatasetReadWithMidReadInsertRequest(BaseModel):
    """A `stream_items()` read with an insert committed in the middle of it.

    The interleaving is driven here rather than by racing two HTTP calls from
    the caller: the reader consumes `pause_after_chunks` chunks, runs the insert
    to completion, and only then consumes the rest. That makes the overlap
    structural — every remaining page is fetched against a backend that already
    holds the new items — where a timing race would leave the test asserting
    whatever the network happened to order.
    """

    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str
    items: list[dict[str, Any]]
    chunk_size: int
    num_threads: int = 1
    # Must be >= 1 (so the read is genuinely in progress) and low enough that
    # pages remain unfetched at the pause — see the route's docstring for the
    # look-ahead the reader keeps in flight.
    pause_after_chunks: int
    workspace: str | None = None


class DatasetReadWithMidReadInsertResponse(BaseModel):
    """What the pinned read returned, and evidence the insert landed inside it.

    `item_ids` is the whole read in the order it was reassembled — the pinned
    result, which must be exactly the pre-insert dataset. The other three fields
    exist to prove the scenario actually happened, because a read that finished
    before the write started returns that same list and would pass on it alone.
    """

    item_ids: list[str]
    # One entry per chunk the read yielded, in order. Short chunks before the
    # last one, or fewer chunks than the dataset needs, mean the read did not
    # cover the dataset the way the caller sized it for.
    chunk_sizes: list[int]
    # Chunks actually consumed at the moment the insert ran — observed by the
    # route, not echoed from the request. Compared against the dataset's total
    # chunk count it shows how many pages were still unfetched behind the write.
    chunks_before_insert: int
    # Items the mid-read insert sent. Zero means nothing was written, so a
    # "nothing changed" result proves nothing.
    inserted: int


class ExperimentItemSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    input: str
    expected_output: str
    task_output: str


class ExperimentEvaluateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    dataset_name: str
    experiment_name: str
    items: list[ExperimentItemSeed]
    dataset_description: str | None = None
    workspace: str | None = None


class ExperimentReadItemsRequest(BaseModel):
    """One `Experiment.get_items()` call, with its paging knobs exposed.

    `page_size` and `num_threads` are `None` by default so the route can tell
    "the caller wants the SDK's default" from "the caller chose the value that
    happens to equal it" — the whole point of the read is comparing the
    defaults against explicit settings, and passing a hardcoded copy of the
    default would compare a value against itself.
    """

    model_config = ConfigDict(extra="forbid")

    experiment_id: str
    max_results: int | None = None
    page_size: int | None = None
    num_threads: int | None = None
    workspace: str | None = None


class ExperimentLifecycleRequest(BaseModel):
    """One experiment, read for its lifecycle fields.

    `ids` on the cancel request rather than a single id because
    `cancel_experiments` takes a sequence, and a caller asserting that the stop
    is scoped to what it named has to be able to name more than one.
    """

    model_config = ConfigDict(extra="forbid")

    experiment_id: str
    workspace: str | None = None


class ExperimentCancelRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    ids: list[str]
    workspace: str | None = None


class ExperimentCancelResponse(BaseModel):
    """What the SDK call returned, which for this endpoint is nothing.

    Stated explicitly rather than answering an empty body: the claim the caller
    makes is that `cancel_experiments` was REACHABLE on the regenerated client
    and did not raise, which is a different claim from the stop having applied —
    that one is only readable off the experiment's own status afterwards.
    """

    requested: int
    returned_none: bool


class ExperimentLifecycleResponse(BaseModel):
    """An experiment's lifecycle as the regenerated Python client deserialises it.

    Every field is `| None` because `ExperimentPublic` types each one optional,
    and that optionality is a fact about the API the caller must assert away
    rather than one this route may paper over: substituting `"completed"` for a
    dropped `status` here would reproduce the backend's own
    `ExperimentStatus.fromString` fallback inside the bridge and make the
    regression invisible.

    `status` is passed through as the raw string the model carries.
    `ExperimentPublicStatus` is a `Literal[...] | Any` union, so pydantic admits
    any value — which means a status the client does not know is reported here
    rather than rejected, and the caller compares it against what it expects.
    """

    experiment_id: str
    status: str | None
    finished_at: str | None
    created_at: str | None
    trace_count: int | None
    dataset_item_count: int | None


class ExperimentItemFingerprint(BaseModel):
    """The identity of one experiment item, in the order the read returned it.

    Deliberately not the whole item: the assertion is that the SAME rows come
    back in the SAME order under every paging knob, so what matters is the
    identity triple and the caller-supplied index that says where the row
    belongs. Returning the full `dataset_item_data` for thousands of rows would
    make the response enormous for no extra discriminating power.
    """

    id: str
    dataset_item_id: str
    trace_id: str
    # The monotonic `idx` the seed wrote onto the dataset item, or None when the
    # row came back without one. Never defaulted to a number: an absent index is
    # how a dropped or corrupted `dataset_item_data` would show, and coercing it
    # to 0 would hide exactly that.
    idx: int | None


class ExperimentReadItemsResponse(BaseModel):
    experiment_id: str
    count: int
    items: list[ExperimentItemFingerprint]


class DatasetExperimentItemsReadRequest(BaseModel):
    """One `ExperimentsClient.find_experiment_items_for_dataset` call.

    Every knob is `None` by default and only forwarded when set, for the reason
    `ExperimentReadItemsRequest` gives: the behaviour under test is what the
    method does when `experiment_ids` is OMITTED, and a route that sent an
    explicit `None` through a different code path — or a hardcoded copy of a
    default — would be testing itself.

    `experiment_ids` is therefore the discriminator between the two reads this
    one method dispatches over, not merely an optional filter: omitted it takes
    the cursor stream opik#9588 added, supplied it takes the pre-existing paged
    read.
    """

    model_config = ConfigDict(extra="forbid")

    dataset_name: str
    project_name: str | None = None
    experiment_ids: list[str] | None = None
    dataset_versions: list[str] | None = None
    filter_string: str | None = None
    max_results: int | None = None
    page_size: int | None = None
    num_threads: int | None = None
    truncate: bool | None = None
    workspace: str | None = None


class DatasetExperimentItemResult(BaseModel):
    """One `ExperimentItemContent` from the dataset-wide read.

    `experiment_id` is `| None` because the dataclass declares it so, and that
    optionality is the whole point of the no-`experiment_ids` read: the caller
    never named the experiments, so the only thing that says which experiment a
    result belongs to is this field. Defaulting it to anything here would make a
    build that stopped populating it read as correct.

    `dataset_item_input` is the seeded item's own `input`, lifted out of
    `dataset_item_data` so a caller can tell WHICH item a result is about
    without transferring the whole record. `None` when the key is absent, never
    `""`: an empty `dataset_item_data` is how a broken join would present, and a
    blank string would make it indistinguishable from an item seeded with one.
    """

    id: str
    dataset_item_id: str
    trace_id: str
    experiment_id: str | None
    dataset_item_input: str | None


class DatasetExperimentItemsReadResponse(BaseModel):
    """What the read returned, or the exception it refused with.

    Both in one shape because one of the method's documented behaviours IS a
    refusal — `experiment_ids` together with `dataset_versions` raises
    `ValueError` — and a route that let that escape as a 500 would make the
    caller assert on an HTTP error body instead of on the exception the SDK
    promises.

    `error_type` is the exception's class name rather than a boolean, so the
    caller pins WHICH error it got: a `ValueError` and a `DatasetVersionNotFound`
    are different claims, and only the name separates them.
    """

    count: int
    items: list[DatasetExperimentItemResult]
    error_type: str | None = None
    error_message: str | None = None


class ExperimentItemScore(BaseModel):
    dataset_item_id: str
    input: str
    expected_output: str
    task_output: str
    score_name: str
    score_value: float


class ExperimentEvaluateResponse(BaseModel):
    experiment_id: str
    experiment_name: str
    dataset_id: str
    item_count: int
    scored_item_count: int
    scores: list[ExperimentItemScore]


class CompareDatasetItemSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    input: str
    expected_output: str


class CompareExperimentSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    experiment_name: str
    # Per-experiment task outputs, aligned by index with the shared dataset
    # items. Keeping task_output off the dataset item is what lets two
    # experiments share the same items (same content hash) yet score
    # differently under Equals(output, expected_output).
    task_outputs: list[str]


class ExperimentCompareSeedRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    dataset_name: str
    items: list[CompareDatasetItemSeed]
    experiments: list[CompareExperimentSeed]
    dataset_description: str | None = None
    workspace: str | None = None


class CompareExperimentResult(BaseModel):
    experiment_id: str
    experiment_name: str
    scores: list[ExperimentItemScore]


class ExperimentCompareSeedResponse(BaseModel):
    dataset_id: str
    dataset_name: str
    item_count: int
    experiments: list[CompareExperimentResult]


class ReadabilityItemSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    #: Stable handle for the row, echoed back on every score so the caller can
    #: pair a score with the text that produced it without matching on the text.
    key: str
    text: str


class ReadabilityEvaluateRequest(BaseModel):
    workspace: str | None = None
    project_name: str
    dataset_name: str
    dataset_description: str | None = None
    experiment_name: str
    items: list[ReadabilityItemSeed]
    #: One `Readability` metric is built per language, all scored in the SAME
    #: `evaluate()` run — which is the only way to reach the module-wide lock.
    languages: list[str]
    task_threads: int = 4


class ReadabilityLocaleScore(BaseModel):
    dataset_item_id: str
    key: str
    language: str
    metric_name: str
    #: The score `evaluate()` produced, with every language's metric running
    #: concurrently in the scoring thread pool.
    evaluated_value: float
    #: The same text and language scored on its own, sequentially, outside
    #: `evaluate()`. This is the uncontended ground truth: if the locale lock
    #: stops holding, `evaluated_value` drifts away from it while this stays put.
    serial_value: float
    #: Surfaced rather than folded into the value, so the caller can refuse a
    #: run whose scores are the 0.0 of a failed metric rather than a real score.
    scoring_failed: bool


class ReadabilityEvaluateResponse(BaseModel):
    experiment_id: str
    experiment_name: str
    dataset_id: str
    item_count: int
    scored_item_count: int
    scores: list[ReadabilityLocaleScore]


class ReadabilityScoreRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    text: str
    language: str


class ReadabilityScoreResponse(BaseModel):
    language: str
    scored: bool
    value: float | None = None
    reading_ease: float | None = None
    #: The exception's class name rather than a boolean, so the caller asserts
    #: WHICH error it got. Before opik#8318 an unknown locale surfaced as a bare
    #: `KeyError(None)` from pyphen; the fix is that it is now a named
    #: `MetricComputationError`, and only the class name can tell those apart.
    error_type: str | None = None
    error_message: str | None = None


class TestSuiteItemSeed(BaseModel):
    model_config = ConfigDict(extra="forbid")

    data: dict[str, Any]
    assertions: list[str] | None = None
    description: str | None = None


class TestSuiteCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    project_name: str
    description: str | None = None
    global_assertions: list[str] = []
    runs_per_item: int | None = None
    pass_threshold: int | None = None
    items: list[TestSuiteItemSeed] | None = None
    workspace: str | None = None


class TestSuiteResponse(BaseModel):
    id: str
    name: str


class TestSuiteRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    suite_name: str
    project_name: str
    task_output: str
    experiment_name: str
    judge_model: str | None = None
    workspace: str | None = None
    # Return every assertion score result the run produced, per item and per
    # run, rather than only the pass/fail tallies.
    #
    # Off by default, and the default is the honest one for the existing
    # callers: a run judged by a real model produces assertion reasons that are
    # model prose, so a spec reading them would be asserting on LLM output. It
    # is opt-in for the one shape where the results are mechanical — a schema
    # item whose type the judge cannot score, where the result is built by the
    # SDK without a provider call and its text is a fixed sentence.
    include_assertions: bool = False


class TestSuiteSchemaItem(BaseModel):
    """One `LLMJudgeSchemaItem` as a caller asks for it.

    `type` is the whole reason this route exists: the public
    `create_test_suite(global_assertions=[...])` / `update_test_settings`
    shorthand builds an `LLMJudge` from plain strings, and every item it writes
    is `BOOLEAN`. A numeric item cannot be expressed through it at all.
    """

    model_config = ConfigDict(extra="forbid")

    name: str
    type: Literal["BOOLEAN", "INTEGER", "DOUBLE"]
    description: str


class TestSuiteEvaluatorSchemaRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    suite_name: str
    project_name: str
    #: In schema order, which is the order the run's results come back in.
    schema_items: list[TestSuiteSchemaItem]
    workspace: str | None = None


class TestSuiteEvaluatorSchemaResponse(BaseModel):
    suite_id: str
    #: The version the write landed on, read back from the backend.
    version_name: str | None
    #: `get_global_assertions()` over a suite re-read after the write.
    global_assertions: list[str]
    #: The evaluator schema as the backend answers it, so a caller can assert
    #: the `type` survived the round trip rather than only the description.
    schema_items: list[TestSuiteSchemaItem]


class TestSuiteAssertionResult(BaseModel):
    """One `ScoreResult` the run produced, with the item and run it came from."""

    dataset_item_id: str
    trial_id: int
    name: str
    value: float
    reason: str | None
    category_name: str | None
    scoring_failed: bool
    metadata: dict[str, Any] | None


class TestSuiteInsertItemsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    suite_name: str
    project_name: str
    items: list[TestSuiteItemSeed]
    # Mirrors TestSuite.insert's own default; see DatasetInsertItemsRequest.
    # Both routes funnel into the same
    # `__internal_api__insert_items_as_dataclasses__`.
    deduplication: bool = True
    workspace: str | None = None
    # How the suite object being inserted into is obtained. The two factories
    # build a suite whose local content-hash state differs, and dedup is decided
    # from that state, so which one a caller went through is part of the
    # scenario rather than an implementation detail:
    #   get_or_create - get_test_suite(), falling back to create (the default,
    #                   and what every other route uses)
    #   list          - get_test_suites(), selecting the suite by name, and
    #                   answering 404 when it matches other than exactly one
    #                   suite. Deliberately no create fallback: a caller asking
    #                   for the listing path is testing that path, so silently
    #                   substituting another one would turn a real regression
    #                   into a pass.
    resolve_via: Literal["get_or_create", "list"] = "get_or_create"


class TestSuiteSyncFile(BaseModel):
    """A sync FILE, stated as content rather than as a path.

    `TestSuite.sync` takes either a list of items or a path to a JSON/YAML file
    holding them, and the two are not the same call: the file form refuses
    `global_assertions`/`global_execution_policy` arguments, because the file
    sets them itself. A caller on the other side of HTTP cannot hand over a
    path — the file has to exist in the process that calls the SDK — so the
    route writes this content to a temporary file and passes that path.

    JSON only, deliberately. `item_sync._parse` reads YAML through `pyyaml`,
    which the SDK declares as an OPTIONAL dependency and raises a dedicated
    ImportError for when it is missing — so a YAML branch here would be a route
    whose behaviour depends on what the bridge's environment happens to have
    resolved, which is the one thing a seed must not be. The two formats share
    every line after `_parse`, so the file CONTRACT (an `items` key, the
    allowed sibling keys, the refusal below) is fully reachable through JSON.
    """

    model_config = ConfigDict(extra="forbid")

    items: list[TestSuiteItemSeed]
    global_assertions: list[str] | None = None
    runs_per_item: int | None = None
    pass_threshold: int | None = None


class TestSuiteSyncRequest(BaseModel):
    """One `TestSuite.sync(...)` call.

    `items` and `sync_file` are the method's own two forms and exactly one must
    be given; the route answers 422 rather than picking, because which form was
    used decides whether the call is legal at all.
    """

    model_config = ConfigDict(extra="forbid")

    suite_name: str
    project_name: str
    #: The inline form: the FULL list the suite must match afterwards.
    items: list[TestSuiteItemSeed] | None = None
    #: The file form. See TestSuiteSyncFile.
    sync_file: TestSuiteSyncFile | None = None
    global_assertions: list[str] | None = None
    runs_per_item: int | None = None
    pass_threshold: int | None = None
    # Return the exception `sync` raised instead of letting it become a 500.
    #
    # Opt-in, and the default is the honest one: for every other caller an
    # exception is a seeding failure and a 500 is the clearest way to say so.
    # The one scenario that needs it is a REFUSAL that is the subject — a file
    # path together with inline global settings, which `sync` rejects with a
    # ValueError — where "the SDK raised" is the assertion rather than an
    # accident, and a route that always raised could only report it as broken
    # plumbing.
    expect_error: bool = False
    workspace: str | None = None


class TestSuiteSyncResponse(BaseModel):
    suite_id: str
    #: The exception type name `sync` raised, or null when the call returned.
    error_type: str | None = None
    #: Its message, so a caller can assert WHICH refusal it hit.
    error_message: str | None = None
    #: `get_global_assertions()` over a suite re-read AFTER the call, so a
    #: caller asserts what the suite now holds rather than what it sent.
    global_assertions: list[str] = []
    #: The suite-level execution policy, likewise re-read. Null only if the
    #: suite carries none at all, which a suite with a version never does.
    runs_per_item: int | None = None
    pass_threshold: int | None = None
    #: The version the suite is on after the call — `v2`, `v3`, … A sync that
    #: changed nothing must leave this where it was.
    version_name: str | None = None


class TestSuiteInsertItemsResponse(BaseModel):
    suite_id: str
    # Items handed to `suite.insert()`, NOT rows written. `insert` deduplicates
    # on the suite's local content hashes, so a request repeating an item the
    # suite already holds still reports it here. Anything asserting on what
    # actually landed has to read the suite back — which is what
    # test-suite-insert-dedup-listed-suite.spec.ts does, and why this field is
    # left as the submitted count rather than given a meaning the SDK does not
    # expose. (`inserted` carries the same "submitted" sense on the dataset
    # routes; changing that is an estate-wide rename, not a per-route fix.)
    inserted: int


class TestSuiteRunResponse(BaseModel):
    experiment_id: str | None
    experiment_name: str | None
    pass_rate: float | None
    items_passed: int
    items_failed: int
    items_total: int
    #: Items the run covered, as `item_results` keys. Distinct from
    #: `items_total` on purpose: a caller asserting "every item was covered"
    #: wants the id set, since a run that covered one item twice and another
    #: never still reports the right total.
    item_ids: list[str] = []
    #: `None` unless the request asked for them, which keeps "the caller did
    #: not ask" distinct from "the run produced no assertion results" — the
    #: second being a real and interesting answer.
    item_assertions: list[TestSuiteAssertionResult] | None = None
    #: Wall-clock seconds `TestSuiteResult` reports for the whole run.
    total_time: float | None = None


class TextPromptCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    prompt: str
    description: str | None = None
    project_name: str | None = None
    workspace: str | None = None


class ChatPromptCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str
    messages: list[dict[str, str]]
    description: str | None = None
    project_name: str | None = None
    workspace: str | None = None


class PromptResponse(BaseModel):
    id: str
    name: str


class AnnotationQueueCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    name: str
    trace_ids: list[str]
    feedback_definition_names: list[str] | None = None
    workspace: str | None = None


class AnnotationQueueResponse(BaseModel):
    id: str
    name: str


class ThreadsEvaluateRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    # Always distinct from project_name in the specs that drive this: the whole
    # point of the flow is that the evaluation_task trace lands in a SEPARATE
    # project from the conversation it scored.
    eval_project_name: str
    thread_id: str
    # Keys the transforms read off each trace's input/output dict. The SDK takes
    # callables; the wire cannot carry one, so the route builds the two lambdas
    # from these and the shape stays the caller's choice.
    trace_input_key: str
    trace_output_key: str
    # When set, evaluate_threads is called with a trace_context_transform that
    # reads this key off trace.metadata. When None the argument is omitted
    # entirely, which is the pre-existing caller shape.
    context_metadata_key: str | None = None
    metric_name: str
    # Fixed score the metric returns. Deterministic on purpose: this flow must
    # be assertable without a provider key or an LLM verdict.
    score_value: float
    score_reason: str
    workspace: str | None = None


class ThreadsEvaluateScore(BaseModel):
    name: str
    value: float
    reason: str | None = None


class ThreadsEvaluateResponse(BaseModel):
    thread_id: str
    eval_project_name: str
    scores: list[ThreadsEvaluateScore]
    # The conversation EXACTLY as the metric's score() received it, as raw
    # dicts. Deliberately not a typed model: the fact under test is whether the
    # `context` KEY is present at all, and any pydantic model with an optional
    # `context` field would serialize an absent key as `"context": null` and
    # destroy the distinction the caller is asserting on.
    conversation: list[dict[str, Any]]


class StreamReadShape(BaseModel):
    """One `search_*` call's paging arguments, exposed verbatim.

    `max_batch_size` is the whole point of the route this belongs to: it is what
    makes a MULTI-PAGE read cheap to provoke. Every other estate call through
    `read_and_parse_full_stream` asks for fewer rows than one page holds, so the
    rewritten cursor arithmetic (opik#8411) has never actually paged.

    Plain ints, not constrained ones: the SDK's own handling of a `max_results`
    that is not a multiple of the batch size — and of one larger than the
    population — is part of what a caller reads this route to assert, so pydantic
    must not reject or round them first.
    """

    model_config = ConfigDict(extra="forbid")

    # Caller-chosen handle, echoed back so a response can be matched to the shape
    # that produced it without depending on list order.
    key: str
    max_results: int
    # Omitted means "the SDK's own default" (MAX_ENDPOINT_BATCH_SIZE, 2000),
    # which is itself one of the shapes worth asserting — a single-page read that
    # must agree with the many-page ones.
    max_batch_size: int | None = None


class StreamReadResult(BaseModel):
    """The ids one shape's read returned, in the order the SDK assembled them.

    Order is carried, not just membership: `read_and_parse_full_stream` appends
    page by page, so a cursor that re-served a page shows up as a duplicate and a
    cursor that skipped one shows up as a gap — and a set comparison would hide
    the first while a count alone would hide both.
    """

    key: str
    ids: list[str]


class StreamReadsRequest(BaseModel):
    """Several `search_traces` / `search_spans` reads of one project, in one call.

    Batched deliberately. Each shape is a whole multi-page read of the same
    seeded population, so issuing them as separate HTTP requests would multiply
    the bridge's client construction and the rate-limit exposure for no
    assertion, and the shapes are only meaningful when compared to each other.
    """

    model_config = ConfigDict(extra="forbid")

    project_name: str
    trace_shapes: list[StreamReadShape] = []
    span_shapes: list[StreamReadShape] = []
    workspace: str | None = None


class StreamReadsResponse(BaseModel):
    traces: list[StreamReadResult] = []
    spans: list[StreamReadResult] = []


class OllamaChatCall(BaseModel):
    """One `chat()` call the ollama-integration route is to make.

    Each field selects a branch of `track_ollama` that is reached no other way,
    so a caller describes the call rather than the assertion:

    - `stream` takes the aggregator path, where the decorator folds a chunk
      sequence into one span instead of ending the span on a `ChatResponse`.
    - `use_async` swaps `ollama.Client` for `ollama.AsyncClient`, which the
      decorator wraps through a separate stream wrapper.
    - `provider` overrides the `ollama` default recorded on every span.
    - `parent_name`, when set, makes the call from inside an `@opik.track`
      function, so the chat span has a parent to be attached to.
    """

    model_config = ConfigDict(extra="forbid")

    # Echoed back so a caller can match a result to its call without relying on
    # order, the same reason `StreamReadShape` carries `key`.
    label: str
    stream: bool = False
    use_async: bool = False
    provider: str | None = None
    parent_name: str | None = None


class OllamaChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    # Echoed by the mock responder onto every chunk, and read back off the span
    # by the caller — so a tracker that stopped recording the requested model
    # fails rather than matching a hardcoded name.
    model: str
    prompt: str
    calls: list[OllamaChatCall]
    workspace: str | None = None


class OllamaChatResult(BaseModel):
    label: str
    # What the caller's own `chat()` returned, aggregated for a streamed call.
    # The tracker must not change it: a wrapper that swallowed the last chunk
    # would be invisible in Opik and obvious here.
    content: str
    model: str
    # How many chunks a streamed call yielded, and 0 for a non-streamed one.
    # Load-bearing: "the streamed call produced ONE span" is only a claim about
    # aggregation if the stream really arrived in several chunks, and a caller
    # that could not see this would pass identically against a one-chunk mock.
    chunk_count: int


class OllamaChatResponse(BaseModel):
    """What the calls returned, plus the facts that live only in the process.

    `double_track_is_noop` is the `opik_tracked` guard: `track_ollama` called
    twice on one client must return the same object with the same bound `chat`,
    and a second wrap would be invisible from the outside except as doubled
    spans — which is a weaker and much slower way to observe it.
    """

    double_track_is_noop: bool
    calls: list[OllamaChatResult]


class TrackedGeneratorCall(BaseModel):
    """One `@opik.track`ed call the generator route is to make.

    `shape` selects HOW the consumer stops, and each value is a way a user stops
    reading a streamed response early — the thing that left no trace at all
    before opik#8518:

    - `break_after` — a `for` loop that `break`s after `take` items, the
      ordinary case.
    - `bare_next` — a single `next()` and nothing more, i.e. a peek.
    - `islice` — `itertools.islice` stopping short of the end, where the
      consumer never touches the generator itself.
    - `consumer_raises` — an exception raised in the CONSUMER's loop body after
      `take` items and caught outside the loop. The generator itself does not
      fail, so this must still be reported as a successful partial span rather
      than an errored one.

    And two controls, which are not early exits at all:

    - `exhaust` — a generator read to the end, which raises `StopIteration` and
      so was always reported.
    - `plain_function` — a tracked NON-generator. Both exist so that "the trace
      is there" cannot be confused with "the SDK reached this environment": a
      red result on an early-exit shape next to a green one on a control is a
      product finding, and a red everywhere is a connectivity problem.
    """

    model_config = ConfigDict(extra="forbid")

    # Also the tracked function's `name`, so the trace is addressable by it.
    # Echoed back for the same reason `OllamaChatCall.label` is: a result is
    # matched to its call rather than to its position.
    label: str
    shape: Literal[
        "break_after",
        "bare_next",
        "islice",
        "consumer_raises",
        "exhaust",
        "plain_function",
    ]
    # How many items the consumer takes before stopping. Ignored by `exhaust`
    # and `plain_function`.
    take: int = 1


class TrackedGeneratorRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    # What the generator yields, in order. Supplied by the caller rather than
    # fixed here so the caller can derive the span output it expects — the
    # decorator records `"".join(str(item) for item in consumed)` — without a
    # second copy of the list living in this file.
    items: list[str]
    calls: list[TrackedGeneratorCall]
    workspace: str | None = None


class TrackedGeneratorResult(BaseModel):
    label: str
    # What the consumer actually received before it stopped. The one fact that
    # exists only inside this process, and what makes the span's output
    # assertable: a span recording more or less than this is wrong, and a
    # caller that could not see it could only assert presence.
    consumed: list[str]
    # The exception type the consumer caught, for `consumer_raises`; null
    # otherwise. Asserted rather than decoration: if the raise never happened,
    # that shape degenerates into `break_after` and proves nothing extra.
    caught: str | None = None


class TrackedGeneratorResponse(BaseModel):
    calls: list[TrackedGeneratorResult]


class MixedScoreItemSeed(BaseModel):
    """One dataset item, naming the value kind its metric should return.

    The KIND rather than the value itself: NaN and infinity are not valid JSON,
    so a caller cannot send them over this bridge at all. Naming them is also
    what makes the seed readable in a failure message — "the item whose metric
    returned nan" beats an item that looks identical to its neighbours.
    """

    key: str
    #: One of `MIXED_SCORE_KINDS` in routes/experiments.py.
    value_kind: str


class MixedScoreEvaluateRequest(BaseModel):
    workspace: str | None = None
    project_name: str
    dataset_name: str
    dataset_description: str | None = None
    experiment_name: str
    metric_name: str
    items: list[MixedScoreItemSeed]
    #: The reason the metric attaches to every score it returns. Asserted to
    #: survive onto `metadata.original_reason` for the ones that are failed.
    reason: str
    #: Length of the string the `long_string` kind returns. The caller picks it
    #: so the 200-character `reprlib` cap is asserted against a value the test
    #: chose rather than one this file fixed.
    long_string_length: int = 260
    task_threads: int = 1


class MixedScoreResult(BaseModel):
    dataset_item_id: str
    key: str
    value_kind: str
    #: What the engine recorded. `0.0` for every failed score.
    score_value: float
    scoring_failed: bool
    #: The engine's own replacement reason, or the metric's for a score it left
    #: alone.
    reason: str | None = None
    #: `metadata.original_value` — a `repr()` of what the metric returned,
    #: capped at 200 characters. Null when the key is absent, never defaulted
    #: to the empty string: "the engine recorded nothing here" and "it recorded
    #: an empty repr" are different facts.
    original_value: str | None = None
    #: `metadata.original_reason` — the metric's own reason, moved aside.
    original_reason: str | None = None


class MixedScoreEvaluateResponse(BaseModel):
    experiment_id: str
    experiment_name: str
    dataset_id: str
    item_count: int
    results: list[MixedScoreResult]
    #: The mean the console prints, or null when every score failed and there
    #: was no denominator — `calculate_aggregated_statistics` drops such a
    #: metric from its dictionary entirely.
    aggregate_mean: float | None = None
    #: `ScoreStatistics.failed_count` — how many of this metric's scores were
    #: left out of the mean.
    aggregate_failed_count: int | None = None
    #: The values that DID make it into the mean, so a caller can assert the
    #: denominator rather than inferring it.
    aggregate_values: list[float] = []


class NumpyPayloadRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    project_name: str
    #: The two traces' names, supplied by the caller so each is addressable in
    #: the UI and in a REST read without the bridge and the spec having to agree
    #: on a naming scheme. They land in the same project on purpose: the
    #: project then holds exactly these two rows, which is what lets a caller
    #: assert a filtered read by EXHAUSTION rather than by finding its own row
    #: in whatever else was there.
    numpy_trace_name: str
    control_trace_name: str
    workspace: str | None = None


class NumpyPayloadResponse(BaseModel):
    numpy_trace_id: str
    control_trace_id: str
    #: The control payload as the plain-Python dict it was built from — what
    #: `jsonable_encoder.encode` must produce for the numpy payload too. Handed
    #: back rather than restated in the spec so the two can never drift apart
    #: silently; the spec still holds its own literal and compares the two, so a
    #: change on this side fails loudly instead of redefining the expectation.
    expected: dict[str, Any]
    #: Attached as a diagnostic, never asserted. The conversion is a property of
    #: the encoder rather than of any numpy release, but a failure here is much
    #: cheaper to read with the version in hand.
    numpy_version: str
