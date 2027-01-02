FEEDBACK_SCORE_SOURCE_SDK = "sdk"
DATASET_SOURCE_SDK = "sdk"

FEEDBACK_SCORES_MAX_BATCH_SIZE = 1000
EXPERIMENT_ITEMS_MAX_BATCH_SIZE = 1000
EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE = 1000

# The bulk endpoint rejects any request whose *serialized* body exceeds 4MB
# (MaxRequestSize.java). The backend measures the whole request, envelope
# fields included, so we batch against a lower ceiling to leave headroom for
# experiment_name/dataset_name/experiment_id/project_name and for the gap
# between our size estimate and real JSON encoding.
EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE_MB = 3.5

# Ceiling on upload threads, matching the file-upload pool. Guards against a
# caller passing an arbitrarily large num_threads.
EXPERIMENT_ITEMS_BULK_MAX_THREADS = 32
DATASET_ITEMS_MAX_BATCH_SIZE = 1000

ANNOTATION_QUEUE_ITEMS_MAX_BATCH_SIZE = 1000
DELETE_TRACE_BATCH_SIZE = 1000
# Larger untruncated pages can run the backend out of memory.
COPY_TRACES_SEARCH_PAGE_SIZE = 500

DATASET_STREAM_BATCH_SIZE = 2000

# Default worker counts for the bulk dataset/experiment transfer paths, so
# callers get the tuned behaviour without passing num_threads themselves.
# Measured at 8 rather than higher: on a 119,903-item upload, 16 threads ran
# 1.2% *slower* than 8, with in-flight requests stuck at ~1.6 and CPU pinned at
# ~101% on both arms. The client saturates a core on serialization well before
# thread count binds, so past 8 the extra workers only add scheduling overhead.
DATASET_ITEMS_READ_NUM_THREADS = 8
DATASET_ITEMS_WRITE_NUM_THREADS = 8
EXPERIMENT_ITEMS_BULK_NUM_THREADS = 8
# Page-size ceiling for reads, deliberately the same as the batch size above: a
# read should never ask the backend for a bigger page than the SDK's own read
# batch, so peak memory stays bounded the way it was before pages were fetched
# in parallel. Unlike the thread ceiling this one rejects rather than clamps --
# silently handing back smaller pages than asked for would look like the
# argument had no effect.
DATASET_ITEMS_READ_MAX_CHUNK_SIZE = DATASET_STREAM_BATCH_SIZE
# Ceiling on dataset read threads. The SDK's httpx client pools 100
# connections, so a caller passing an arbitrarily large num_threads would
# otherwise queue pages behind the pool instead of speeding anything up.
DATASET_ITEMS_READ_MAX_THREADS = 32
# Ceiling on dataset write threads, the counterpart to the read one above. One
# knob sizes both the compressor pool and the upload's byte budget (two batches
# per worker), so an unbounded value authorises an unbounded resident bound.
DATASET_ITEMS_WRITE_MAX_THREADS = 32

# Page size for the experiment Compare-view read behind Experiment.get_items().
# Counts dataset-item rows, the unit the endpoint pages by: a row carries one
# experiment item per experiment id in the request, so a multi-experiment read
# yields more items than this. The read is round-trip bound rather than payload
# bound -- per-page latency is close to flat across sizes -- so the page count
# is what this trades against per-response size. Same value as the dataset read's
# batch size, so the two reads page at one size.
EXPERIMENT_ITEMS_READ_PAGE_SIZE = DATASET_STREAM_BATCH_SIZE
# Ceiling on that page size, matching the dataset read's own chunk ceiling so
# one knob does not authorise a much larger response than the other. The backend
# endpoint declares @Min(1) and no @Max, so this bounds a single response for
# the caller rather than mirroring a server limit.
EXPERIMENT_ITEMS_READ_MAX_PAGE_SIZE = DATASET_ITEMS_READ_MAX_CHUNK_SIZE

# Parallel dataset insert requires a backend that serializes concurrent dataset
# version writes. On backends older than this version, concurrent batches
# sharing one batch_group_id raced and could 500 or silently drop rows; 2.2.8 is
# the first release containing the fix (OPIK-7264,
# https://github.com/comet-ml/opik/pull/7518). Not user-tunable: lowering it
# re-opens that race.
MIN_BACKEND_VERSION_FOR_PARALLEL_INSERT = "2.2.8"
